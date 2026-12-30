//! Loopback-only RFC 1928/1929 gateway. The instance's public data plane has
//! overlay-only routing. Neither the gateway nor DNS falls back to the Internet.
use anyhow::{Result, anyhow, bail, ensure};
use easytier::instance::factory::NativeCoreInstance;
use serde_json::Value;
use std::{
    collections::{BTreeMap, HashMap},
    net::{Ipv4Addr, SocketAddr},
    sync::{Arc, Mutex},
    time::Duration,
};
use subtle::ConstantTimeEq;
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream, UdpSocket},
    task::{JoinHandle, JoinSet},
    time::{Instant, timeout},
};
use uuid::Uuid;

static TASKS: Mutex<BTreeMap<Uuid, JoinHandle<()>>> = Mutex::new(BTreeMap::new());
const WAIT: Duration = Duration::from_secs(12);

struct Gateway {
    core: Arc<NativeCoreInstance>,
    password: String,
    domain: String,
}

pub async fn start(id: Uuid, core: Arc<NativeCoreInstance>, req: &Value) -> Result<()> {
    fn ports(list: &Value) -> Result<Vec<u16>> {
        list.as_array()
            .into_iter()
            .flatten()
            .map(|p| {
                let p = p.as_u64().unwrap_or(0);
                ensure!((1..=65535).contains(&p), "服务端口无效");
                Ok(p as u16)
            })
            .collect()
    }
    if req["proxyOnly"] == true {
        core.peer_manager()
            .mobile_power()
            .allow_services(ports(&req["tcp"])?, ports(&req["udp"])?);
    }
    let Some(port) = req["port"].as_u64() else {
        return Ok(());
    };
    ensure!((1024..=65535).contains(&port), "本地代理端口无效");
    let password = req["password"].as_str().unwrap_or("");
    ensure!((16..=128).contains(&password.len()), "请重置本地代理密码");
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, port as u16))
        .await
        .map_err(|_| anyhow!("无法监听本地代理，端口 {port} 可能已占用"))?;
    let gateway = Arc::new(Gateway {
        core,
        password: password.to_owned(),
        domain: req["config"]["dns"]["domain"]
            .as_str()
            .unwrap_or("et.net")
            .trim_end_matches('.')
            .to_ascii_lowercase(),
    });
    let job = tokio::spawn(async move {
        let mut sessions = JoinSet::new();
        loop {
            tokio::select! {
                res=listener.accept(), if sessions.len()<128 => {
                    let Ok((tcp,source))=res else {
                        tokio::time::sleep(Duration::from_millis(200)).await;
                        continue;
                    };
                    if source.ip()!=Ipv4Addr::LOCALHOST {continue;}
                    let gateway=gateway.clone();
                    sessions.spawn(async move { let _=gateway.serve(tcp).await; });
                }
                _=sessions.join_next(), if !sessions.is_empty()=> {}
            }
        }
    });
    if let Some(old) = TASKS.lock().unwrap().insert(id, job) {
        old.abort();
    }
    Ok(())
}

pub async fn close(id: Option<Uuid>) {
    let tasks: Vec<_> = {
        let mut map = TASKS.lock().unwrap();
        match id {
            Some(id) => map.remove(&id).into_iter().collect(),
            None => std::mem::take(&mut *map).into_values().collect(),
        }
    };
    for job in tasks {
        job.abort();
        let _ = job.await;
    }
}

enum Host {
    V4(Ipv4Addr),
    Name(String),
}

fn target(buf: &[u8]) -> Option<(Host, u16, usize)> {
    let (host, end) = match *buf.first()? {
        1 => (
            Host::V4(Ipv4Addr::from(<[u8; 4]>::try_from(buf.get(1..5)?).ok()?)),
            5,
        ),
        3 => {
            let n = *buf.get(1)? as usize;
            if n == 0 {
                return None;
            }
            let name = std::str::from_utf8(buf.get(2..2 + n)?).ok()?.to_owned();
            (Host::Name(name), n + 2)
        }
        _ => return None,
    };
    let port = u16::from_be_bytes([*buf.get(end)?, *buf.get(end + 1)?]);
    (port != 0).then_some((host, port, end + 2))
}

fn address(v4: Ipv4Addr, port: u16) -> [u8; 7] {
    let [a, b, c, d] = v4.octets();
    let [hi, lo] = port.to_be_bytes();
    [1, a, b, c, d, hi, lo]
}

async fn reply(socket: &mut TcpStream, status: u8, port: u16) -> Result<()> {
    let mut rep = [5, status, 0, 1, 0, 0, 0, 0, 0, 0];
    if port != 0 {
        rep[3..].copy_from_slice(&address(Ipv4Addr::LOCALHOST, port));
    }
    socket.write_all(&rep).await?;
    Ok(())
}

impl Gateway {
    async fn resolve(&self, host: Host, port: u16) -> Result<SocketAddr> {
        let ip = match host {
            Host::V4(v) => v,
            Host::Name(name) => {
                let lower = name.trim_end_matches('.').to_ascii_lowercase();
                if let Ok(v) = lower.parse::<Ipv4Addr>() {
                    v
                } else {
                    let label = lower
                        .strip_suffix(&format!(".{}", self.domain))
                        .unwrap_or(&lower);
                    let mut found = None;
                    for node in self.core.route_snapshots().await {
                        if !node.hostname.eq_ignore_ascii_case(label) {
                            continue;
                        }
                        if let Some(ip) = node.ipv4_addr.and_then(|a| a.address) {
                            ensure!(found.is_none(), "节点名称重复");
                            found = Some(ip.to_string().parse::<Ipv4Addr>()?);
                        }
                    }
                    found.ok_or_else(|| anyhow!("找不到节点"))?
                }
            }
        };
        ensure!(
            !ip.is_loopback() && !ip.is_unspecified() && !ip.is_multicast() && !ip.is_broadcast(),
            "无效目标"
        );
        let local = self
            .core
            .peer_manager()
            .mobile_addresses()
            .0
            .map(|ip| ip.address());
        ensure!(local != Some(ip), "不能通过代理访问自身");
        Ok((ip, port).into())
    }

    async fn handshake(&self, tcp: &mut TcpStream) -> Result<(u8, Host, u16)> {
        ensure!(tcp.read_u8().await? == 5, "SOCKS version");
        let mut methods = vec![0; tcp.read_u8().await? as usize];
        tcp.read_exact(&mut methods).await?;
        if !methods.contains(&2) {
            tcp.write_all(&[5, 255]).await?;
            bail!("认证必需");
        }
        tcp.write_all(&[5, 2]).await?;
        ensure!(tcp.read_u8().await? == 1, "认证方式无效");
        let mut user = vec![0; tcp.read_u8().await? as usize];
        tcp.read_exact(&mut user).await?;
        let mut pass = vec![0; tcp.read_u8().await? as usize];
        tcp.read_exact(&mut pass).await?;
        let accepted = bool::from(pass.ct_eq(self.password.as_bytes())) && user == b"easytier";
        pass.fill(0);
        tcp.write_all(&[1, u8::from(!accepted)]).await?;
        ensure!(accepted, "认证未通过");
        let mut header = [0; 4];
        tcp.read_exact(&mut header).await?;
        ensure!(header[0] == 5 && header[2] == 0, "无效请求");
        let mut body = vec![header[3]];
        match header[3] {
            1 => body.resize(7, 0),
            3 => {
                let n = tcp.read_u8().await?;
                body.push(n);
                body.resize(n as usize + 4, 0);
            }
            4 if header[1] == 3 => body.resize(19, 0),
            _ => {
                reply(tcp, 8, 0).await?;
                bail!("地址类型不支持")
            }
        }
        let start = if header[3] == 3 { 2 } else { 1 };
        tcp.read_exact(&mut body[start..]).await?;
        if header[1] == 3 {
            let n = body.len();
            return Ok((
                3,
                Host::V4(Ipv4Addr::LOCALHOST),
                u16::from_be_bytes([body[n - 2], body[n - 1]]),
            ));
        }
        let (host, port, _) = target(&body).ok_or_else(|| anyhow!("无效目标"))?;
        Ok((header[1], host, port))
    }

    async fn serve(&self, mut tcp: TcpStream) -> Result<()> {
        let (command, host, port) = timeout(WAIT, self.handshake(&mut tcp)).await??;
        match command {
            1 => {
                let dest = match self.resolve(host, port).await {
                    Ok(d) => d,
                    Err(_) => return reply(&mut tcp, 4, 0).await,
                };
                let Ok(mut stream) = self.core.data_plane_tcp_connect(dest, WAIT).await else {
                    return reply(&mut tcp, 5, 0).await;
                };
                reply(&mut tcp, 0, 0).await?;
                tokio::io::copy_bidirectional(&mut tcp, &mut stream).await?;
            }
            3 => self.udp(tcp, port).await?,
            _ => reply(&mut tcp, 7, 0).await?,
        }
        Ok(())
    }

    async fn udp(&self, mut tcp: TcpStream, source_port: u16) -> Result<()> {
        let relay = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).await?;
        let Ok(overlay) = self.core.data_plane_udp_bind(0, WAIT).await else {
            return reply(&mut tcp, 4, 0).await;
        };
        reply(&mut tcp, 0, relay.local_addr()?.port()).await?;
        let mut from_client = vec![0; 65535];
        let mut from_peer = vec![0; 65535];
        let mut client = if source_port != 0 {
            Some(SocketAddr::from((Ipv4Addr::LOCALHOST, source_port)))
        } else {
            None
        };
        let mut allowed = HashMap::<SocketAddr, Instant>::new();
        let mut closed = [0u8; 1];
        loop {
            tokio::select! {
                _=tcp.read(&mut closed)=>break,
                _=tokio::time::sleep(Duration::from_secs(300))=>break,
                res=relay.recv_from(&mut from_client)=>{
                    let (n,src)=res?;
                    if src.ip()!=Ipv4Addr::LOCALHOST || client.is_some_and(|a|a!=src) ||
                       n<4 || from_client[..3]!=[0,0,0]{continue}
                    let Some((host,port,head))=target(&from_client[3..n]) else{continue};
                    let Ok(dst)=self.resolve(host,port).await else{continue};
                    client=Some(src);
                    allowed.retain(|_,ts|ts.elapsed()<Duration::from_secs(180));
                    if allowed.len()>=256 && !allowed.contains_key(&dst){continue}
                    if overlay.send_to(&from_client[3+head..n],dst).await.is_ok(){
                        allowed.insert(dst,Instant::now());
                    }
                }
                res=overlay.recv_from(&mut from_peer[10..])=>{
                    let (n,src)=res?;
                    let Some(dest)=client else{continue};
                    let SocketAddr::V4(a)=src else{continue};
                    if !allowed.get(&src).is_some_and(|ts|ts.elapsed()<Duration::from_secs(180)){continue}
                    from_peer[3..10].copy_from_slice(&address(*a.ip(),a.port()));
                    relay.send_to(&from_peer[..10+n],dest).await?;
                }
            }
        }
        Ok(())
    }
}
