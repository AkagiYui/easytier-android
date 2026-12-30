use anyhow::{Result, anyhow, ensure};
use easytier::common::config::{ConfigLoader, TomlConfig};
use serde_json::{Value, json};
use uuid::Uuid;

fn encode(value: &Value) -> Result<String> {
    toml::to_string(value).map_err(|_| anyhow!("配置不能转换为 TOML，请检查字段类型"))
}

fn parse(text: &str) -> Result<Value> {
    let table = toml::from_str::<toml::Table>(text).map_err(|e| {
        let pos = e.span().map(|s| {
            text.as_bytes()[..s.start.min(text.len())]
                .iter()
                .filter(|&&b| b == b'\n')
                .count()
                + 1
        });
        anyhow!(
            "TOML 语法错误{}",
            pos.map(|n| format!("，请检查第 {n} 行"))
                .unwrap_or_default()
        )
    })?;
    Ok(serde_json::to_value(table)?)
}

fn checked(value: &Value) -> Result<TomlConfig> {
    let table = value
        .as_object()
        .ok_or_else(|| anyhow!("配置必须为 TOML 表"))?;
    for key in [
        "credential_file",
        "netns",
        "source",
        "rpc_portal",
        "file_logger",
        "console_logger",
        "config_server",
    ] {
        ensure!(
            !table.contains_key(key),
            "移动端不支持字段 {key}，请移除后重试"
        );
    }
    ensure!(
        value["flags"]["enable_encryption"] != false,
        "不能关闭传输加密"
    );
    ensure!(
        value["flags"]["proxy_forward_by_system"] != true,
        "Android 仅支持用户态转发"
    );
    if let Some(proxy) = table.get("socks5_proxy") {
        let valid = proxy
            .as_str()
            .and_then(|v| v.strip_prefix("socks5://127.0.0.1:"))
            .and_then(|p| p.trim_end_matches('/').parse::<u16>().ok())
            .is_some_and(|p| p >= 1024);
        ensure!(valid, "SOCKS5 只支持 127.0.0.1 和 1024–65535 端口");
    }
    let text = encode(value)?;
    let config = TomlConfig::new_from_str(&text)
        .map_err(|_| anyhow!("核心未通过校验，请检查地址、协议和高级配置的字段类型"))?;
    if table.contains_key("ipv4") {
        let ip = config
            .get_ipv4()
            .ok_or_else(|| anyhow!("IPv4 地址或前缀长度无效"))?;
        let addr = ip.address();
        ensure!(
            ip.network_length() != 0
                && !addr.is_loopback()
                && !addr.is_unspecified()
                && !addr.is_multicast()
                && addr.octets()[0] < 224,
            "请使用有效的虚拟 IPv4 地址"
        );
    }
    if table.contains_key("ipv6") {
        let ip = config
            .get_ipv6()
            .ok_or_else(|| anyhow!("IPv6 地址或前缀长度无效"))?;
        let addr = ip.address();
        ensure!(
            ip.network_length() != 0
                && !addr.is_loopback()
                && !addr.is_unspecified()
                && !addr.is_multicast(),
            "请使用有效的虚拟 IPv6 地址"
        );
    }
    let flags = config.get_flags();
    ensure!(
        (400..=9000).contains(&flags.mtu),
        "MTU 需要在 400–9000 之间"
    );
    ensure!(
        (1..=16).contains(&flags.multi_thread_count),
        "工作线程需要在 1–16 之间"
    );
    ensure!(
        !(flags.enable_kcp_proxy && flags.enable_quic_proxy),
        "KCP 与 QUIC 代理只能选一项"
    );
    ensure!(
        !(flags.disable_p2p && (flags.p2p_only || flags.need_p2p)),
        "直连策略互相冲突"
    );
    ensure!(
        !flags.p2p_only || !flags.lazy_p2p,
        "仅直连不能同时开启按需直连"
    );
    for peer in config.get_peers() {
        let u = peer.uri;
        if u.scheme() == "derp" {
            ensure!(
                value["secure_mode"]["enabled"] == true,
                "DERP 需要开启安全模式"
            );
            ensure!(
                u.query().is_none() && u.fragment().is_none() && matches!(u.path(), "" | "/"),
                "DERP 仅支持域名和端口"
            );
        }
        ensure!(
            matches!(
                u.scheme(),
                "tcp" | "udp" | "wg" | "ws" | "wss" | "quic" | "derp"
            ) && u.host().is_some()
                && (u.port_or_known_default().is_some_and(|p| p > 0)
                    || u.scheme() == "derp" && u.port().is_none())
                && u.username().is_empty()
                && u.password().is_none(),
            "对端需使用有效的 tcp、udp、wg、ws、wss、quic 或 derp 地址"
        );
    }
    Ok(config)
}

pub fn convert(req: &Value) -> Result<Value> {
    if req["op"] == "parse" {
        let value = parse(req["toml"].as_str().unwrap_or(""))?;
        checked(&value)?;
        return Ok(value);
    }
    let config = &req["config"];
    if req["op"] != "render" {
        checked(config)?;
    }
    Ok(json!({"toml":encode(config)?}))
}

pub fn runtime(req: &Value, id: Uuid) -> Result<TomlConfig> {
    let mut value = req["config"].clone();
    // The app owns the authenticated proxy. The upstream listener is unauthenticated.
    value
        .as_object_mut()
        .ok_or_else(|| anyhow!("配置无效"))?
        .remove("socks5_proxy");
    let socks = req["proxyOnly"] == true;
    value["instance_id"] = json!(id);
    value["flags"]["no_tun"] = json!(socks);
    value["flags"]["enable_encryption"] = json!(true);
    value["flags"]["dev_name"] = json!("");
    if value["flags"]["bind_device"].is_null() {
        value["flags"]["bind_device"] = json!(false);
    }
    if socks {
        let port = req["port"].as_u64().unwrap_or(0);
        ensure!((1024..=65535).contains(&port), "本地代理端口无效");
        value["flags"]["use_smoltcp"] = json!(true);
    }
    checked(&value)
}
