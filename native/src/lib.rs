//! The public bridge is intentionally small: no management port, shell, files or RPC.
mod config;
mod peers;
mod route_table;
mod socks;
mod uplink;
use anyhow::{Result, anyhow, bail, ensure};
use easytier::{
    common::{config::ConfigLoader, global_ctx::GlobalCtxEvent as Event},
    instance::factory::{
        NativeInstanceManager, attach_mobile_tun_fd, get_mobile_tun_config,
        native_instance_manager_with_runtime, subscribe_native_instance_event,
    },
    socket_protector::{NativeSocketProtector, set_native_socket_protector},
};
use easytier_core::instance::manager::ConfigFileControl;
use jni::{
    JNIEnv, JavaVM,
    objects::{GlobalRef, JClass, JObject, JString, JValue},
    sys::{jboolean, jstring},
};
use serde_json::{Value, json};
use std::{
    collections::VecDeque,
    io,
    sync::{Arc, LazyLock, Mutex},
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tokio::runtime::Runtime;
use uuid::Uuid;

struct Protector {
    vm: JavaVM,
    service: GlobalRef,
}

#[async_trait::async_trait]
impl NativeSocketProtector for Protector {
    async fn protect(&self, socket_handle: u64) -> io::Result<()> {
        let fd = i32::try_from(socket_handle).map_err(io::Error::other)?;
        let mut env = self.vm.attach_current_thread().map_err(io::Error::other)?;
        let result = env
            .call_method(
                self.service.as_obj(),
                "protectSocket",
                "(I)Z",
                &[JValue::Int(fd)],
            )
            .and_then(|v| v.z());
        if matches!(result, Ok(true)) {
            return Ok(());
        }
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
        Err(io::ErrorKind::PermissionDenied.into())
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akagiyui_easytier_engine_Native_setProtector(
    env: JNIEnv,
    _: JClass,
    service: JObject,
) -> jboolean {
    if service.is_null() {
        set_native_socket_protector(None);
    } else if let (Ok(vm), Ok(service)) = (env.get_java_vm(), env.new_global_ref(service)) {
        set_native_socket_protector(Some(Arc::new(Protector { vm, service })));
    } else {
        return 0;
    }
    1
}

struct Engine {
    manager: NativeInstanceManager,
    rt: Runtime,
}

static ENGINE: LazyLock<Engine> = LazyLock::new(|| {
    let rt = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .thread_name("et-control")
        .build()
        .expect("runtime");
    Engine {
        manager: native_instance_manager_with_runtime(rt.handle().clone()),
        rt,
    }
});
static EVENTS: Mutex<VecDeque<Value>> = Mutex::new(VecDeque::new());

fn log(id: Uuid, level: &str, message: &str) {
    let at = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64;
    let mut q = EVENTS.lock().unwrap_or_else(|e| e.into_inner());
    if q.len() >= 128 {
        q.pop_front();
    }
    q.push_back(json!({"id":id,"at":at,"level":level,"message":message}));
}

fn observe(id: Uuid, manager: &NativeInstanceManager) {
    let Some(mut sub) = manager
        .instance(id)
        .and_then(|i| subscribe_native_instance_event(&i))
    else {
        return;
    };
    tokio::spawn(async move {
        loop {
            use tokio::sync::broadcast::error::RecvError;
            let event = match sub.recv().await {
                Err(RecvError::Lagged(_)) => continue,
                Err(RecvError::Closed) => break,
                Ok(event) => event,
            };
            // Keep protocol details useful. Never forward raw errors, URLs or secrets to Android logs.
            match event {
                Event::TunDeviceReady(_) => log(id, "info", "虚拟网卡已就绪"),
                Event::TunDeviceError(_) => log(id, "error", "虚拟网卡初始化失败"),
                Event::PeerAdded(peer) => log(id, "info", &format!("节点 {peer} 已上线")),
                Event::PeerRemoved(peer) => log(id, "info", &format!("节点 {peer} 已离线")),
                Event::ListenerAddFailed(..) => log(id, "warn", "监听失败，请检查端口占用和地址"),
                Event::ConnectError(..) => log(id, "warn", "连接对端失败，正在重试"),
                Event::DhcpIpv4Changed(..) | Event::DhcpIpv6Changed(..) => {
                    log(id, "info", "虚拟地址已更新")
                }
                Event::DhcpIpv4Conflicted(..) | Event::DhcpIpv6Conflicted(..) => {
                    log(id, "warn", "自动分配的地址存在冲突")
                }
                Event::ProxyCidrsUpdated(..) => log(id, "info", "对端共享路由已更新"),
                Event::VpnPortalStarted(_) => log(id, "info", "WireGuard 门户已启动"),
                Event::VpnPortalClientConnected(..) => log(id, "info", "门户客户端已连接"),
                Event::VpnPortalClientDisconnected(..) => log(id, "info", "门户客户端已断开"),
                _ => {}
            }
        }
    });
}

fn parse_id(v: &Value) -> Result<Uuid> {
    Uuid::parse_str(v.as_str().unwrap_or("")).map_err(|_| anyhow!("无效的网络 ID"))
}

async fn command(request: &Value) -> Result<Value> {
    let m = &ENGINE.manager;
    match request["op"].as_str().unwrap_or("") {
        "start" => {
            let id = parse_id(&request["id"])?;
            ensure!(m.instance(id).is_none(), "网络已经启动");
            let cfg = config::runtime(request, id)?;
            let actual = m
                .run_network_instance(cfg, ConfigFileControl::STATIC_CONFIG)
                .map_err(|_| anyhow!("无法启动核心，请检查虚拟地址、端口与网络选项"))?;
            let core = m.instance(actual).ok_or_else(|| anyhow!("网络未就绪"))?;
            if let Err(e) = socks::start(actual, core, request).await {
                let _ = m.delete_network_instances([actual]).await;
                return Err(e);
            }
            observe(actual, m);
            Ok(json!({"id":actual}))
        }
        "stop" => {
            let id = parse_id(&request["id"])?;
            socks::close(Some(id)).await;
            m.delete_network_instances([id])
                .await
                .map_err(|_| anyhow!("无法停止网络"))?;
            Ok(json!({}))
        }
        "clear" => {
            socks::close(None).await;
            m.retain_network_instances(&[])
                .await
                .map_err(|_| anyhow!("无法停止全部网络"))?;
            uplink::close();
            EVENTS.lock().unwrap_or_else(|e| e.into_inner()).clear();
            Ok(json!({}))
        }
        "status" => {
            ensure!(
                uplink::healthy(),
                "外部代理转发已停止，请检查外部代理后重连"
            );
            let detailed = request["detail"] == true;
            let mut result = Vec::new();
            let mut ids = Vec::new();
            for instance in m.instances() {
                let id = instance.instance_id();
                let config = instance
                    .toml_config()
                    .ok_or_else(|| anyhow!("实例配置不可用"))?;
                let flags = config.get_flags();
                let (ipv4, ipv6) = instance.peer_manager().mobile_addresses();
                let power = instance.peer_manager().mobile_power();
                let mut row = json!({
                    "id":id,"state":format!("{:?}",instance.state()),
                    "failed":instance.latest_error().is_some(),
                    "ip":ipv4.map(|v|format!("{v:#}")),
                    "ipv6":ipv6.map(|v|format!("{v:#}")),
                    "peerId":instance.peer_id().to_string(),
                    "stage":if power.deep(){2}else if power.saving(){1}else{0},
                    "mtu":flags.mtu,
                });
                if instance.is_ready() {
                    if !flags.no_tun {
                        ids.push(id);
                    }
                    if detailed {
                        row["peers"] = peers::list(&instance).await;
                    }
                }
                result.push(row);
            }
            ids.sort();
            let tun = get_mobile_tun_config(m, &ids).await;
            let events = EVENTS
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .drain(..)
                .collect::<Vec<_>>();
            Ok(json!({"rows":result,"tun":tun,"events":events}))
        }
        "attach" => {
            let fd = i32::try_from(
                request["fd"]
                    .as_u64()
                    .ok_or_else(|| anyhow!("无效的网卡"))?,
            )?;
            let ids = request["ids"]
                .as_array()
                .ok_or_else(|| anyhow!("没有指定网络"))?
                .iter()
                .map(parse_id)
                .collect::<Result<Vec<_>>>()?;
            ensure!(fd == 0 || !ids.is_empty(), "没有可用的网络");
            if uplink::active() {
                attach_mobile_tun_fd(m, 0, None)
                    .await
                    .map_err(|_| anyhow!("原网卡未能释放"))?;
                uplink::close();
            }
            let endpoint = if fd != 0 && request["uplink"].is_object() {
                uplink::open(fd, &request["uplink"])?
            } else {
                fd
            };
            let attached = attach_mobile_tun_fd(m, endpoint, Some(&ids))
                .await
                .map_err(|_| anyhow!("核心无法接管虚拟网卡，请检查地址与路由冲突"))?;
            Ok(json!(attached))
        }
        "portal" => {
            let id = parse_id(&request["id"])?;
            let name = request["client"].as_str().unwrap_or("");
            let instance = m.instance(id).ok_or_else(|| anyhow!("请先连接网络"))?;
            let snapshot = instance.vpn_portal_info().await;
            let peer = snapshot
                .clients
                .iter()
                .find(|p| p.name == name && !p.client_config.is_empty())
                .ok_or_else(|| anyhow!("门户未就绪，请先保存并连接网络"))?;
            Ok(json!({"conf":peer.client_config}))
        }
        "power" => {
            let elapsed = request["elapsed"].as_u64().unwrap_or(0);
            let mut out = json!({});
            for instance in m.instances() {
                let id = instance.instance_id().to_string();
                let (level, idle) = instance
                    .peer_manager()
                    .mobile_power()
                    .sample(elapsed, request["eligible"][&id] == true);
                out[&id] = json!({"stage":level,"idle":idle});
            }
            Ok(out)
        }
        _ => bail!("不支持的操作"),
    }
}

fn request(input: &str) -> Result<Value> {
    ensure!(input.len() <= 512 * 1024, "配置文件过大");
    let req: Value = serde_json::from_str(input).map_err(|_| anyhow!("请求格式错误"))?;
    match req["op"].as_str() {
        Some("parse" | "format" | "render") => config::convert(&req),
        Some("version") => Ok(json!({"version":easytier::VERSION})),
        _ => ENGINE.rt.block_on(async {
            // Never abandon a half-completed teardown or TUN handoff.
            if req["op"] == "status" {
                tokio::time::timeout(Duration::from_secs(3), command(&req))
                    .await
                    .map_err(|_| anyhow!("核心状态获取超时"))?
            } else {
                command(&req).await
            }
        }),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akagiyui_easytier_engine_Native_call(
    mut env: JNIEnv,
    _: JClass,
    text: JString,
) -> jstring {
    let response = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let input: String = env
            .get_string(&text)
            .map_err(|_| anyhow!("无法读取配置"))?
            .into();
        request(&input)
    }));
    let value = match response {
        Ok(Ok(val)) => json!({"data":val}),
        Ok(Err(error)) => json!({"error":error.to_string()}),
        Err(_) => json!({"error":"核心处理异常，请检查配置"}),
    };
    env.new_string(value.to_string())
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}
