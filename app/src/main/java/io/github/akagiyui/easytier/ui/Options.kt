package io.github.akagiyui.easytier.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun Basic(d: Draft) {
    val root = d.root
    val id = root.child("network_identity")
    Panel {
        Title("网络与设备")
        root.Input("instance_name", "配置名称", "留空时使用网络名称")
        id.Input("network_name", "网络名称", "同一网络的设备需保持一致", required = true)
        id.Input("network_secret", "网络密钥", secret = true, required = true)
        root.Input("hostname", "设备名称", required = true)
        Toggle("启动时自动连接", d.profile.auto, "打开应用时连接本网络") { d.profile = d.profile.copy(auto = it) }
    }
    Panel {
        Title("节点与监听")
        root.Multi("peer", "初始节点 · 每行一个", "tcp://node.example.org:11010", "uri")
        root.Multi("listeners", "监听地址 · 每行一个", "udp://0.0.0.0:11010")
        Detail("支持 TCP、UDP、WebSocket、WireGuard 和 QUIC。不同网络请使用不同监听端口。")
    }
    Panel {
        Title("虚拟地址")
        val auto = root.json.dhcp()
        Toggle("自动分配 IPv4", auto) {
            root.set("dhcp", it)
            if (it) root.clear("ipv4")
        }
        if (!auto) root.Input("ipv4", "IPv4 地址", "192.0.2.2/24")
        else {
            val pool = root.str("dhcp").takeIf { it != "true" } ?: ""
            Field("自动分配网段 · 可选", pool, "如 192.0.2.0/24") {
                root.set("dhcp", it.ifBlank { null } ?: true)
            }
        }
        val auto6 = root.bool("dhcpv6") || root.str("dhcpv6").contains('/')
        Toggle("自动分配 IPv6", auto6) {
            root.set("dhcpv6", it)
            if (it) root.clear("ipv6")
        }
        if (!auto6) root.Input("ipv6", "IPv6 地址 · 可选", "fd00:1234::2/64")
        else
            Field("IPv6 分配网段 · 可选", root.str("dhcpv6").takeIf { it != "true" } ?: "") {
                root.set("dhcpv6", it.ifBlank { null } ?: true)
            }
        root.child("flags").Number("mtu", "MTU", "1380")
    }
}

@Composable
fun Power(d: Draft) {
    val p = d.profile
    Panel {
        Title("连接与省电")
        Policy.entries.forEach { mode ->
            val help =
                when (mode) {
                    Policy.SMART -> "熄屏且未充电时，空闲 5 分钟进入轻度省电，15 分钟进入深度省电。保留网络，收发业务流量后恢复。"
                    Policy.ONLINE -> "不主动降低探测频率，适合需要随时远程访问的设备。"
                    Policy.IDLE -> "熄屏且未充电时，达到指定空闲时长后断开。需手动重连。"
                    Policy.CHARGING -> "拔下电源时暂停，恢复供电后自动连接。"
                }
            Row(
                Modifier.fillMaxWidth()
                    .clip(smallCorners)
                    .clickable {
                        d.profile = p.copy(policy = mode)
                    }
                    .padding(vertical = 5.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RadioButton(mode == p.policy, onClick = null)
                Column(Modifier.weight(1f)) {
                    Text(mode.title, fontWeight = FontWeight.Medium)
                    Detail(help)
                }
            }
        }
        if (p.policy == Policy.IDLE) {
            val t = d.text["idle"] ?: p.idleMinutes.toString()
            Field("空闲时长 · 分钟", t, "1–1440", number = true) {
                if (it.length <= 4) {
                    d.text["idle"] = it
                    d.profile = p.copy(idleMinutes = it.toIntOrNull() ?: 0)
                }
            }
        }
    }
    Panel {
        Title("连接条件")
        Toggle("仅在 Wi-Fi 下连接", p.wifi, "离开 Wi-Fi 自动暂停，恢复后重连") { d.profile = p.copy(wifi = it) }
        if (p.policy != Policy.CHARGING) {
            Detail(if (p.minBattery == 0) "不限制电量" else "未充电且电量 ≤ ${p.minBattery}% 时暂停")
            Slider(
                p.minBattery.toFloat(),
                { d.profile = p.copy(minBattery = it.toInt()) },
                valueRange = 0f..80f,
                steps = 15,
            )
        }
        Detail("不持有永久唤醒锁。Android 休眠和厂商后台策略仍可能推迟恢复或影响远程访问。")
    }
}

@Composable
fun Strategy(f: Node) {
    Panel {
        Title("选路与打洞")
        f.Choice(
            "default_protocol",
            "首选传输协议",
            listOf("tcp", "udp", "wg", "ws", "wss", "quic"),
            listOf("TCP", "UDP", "WG", "WS", "WSS", "QUIC"),
        )
        f.Toggle("latency_first", "延迟优先", "优先选择低延迟路径")
        f.Toggle("enable_ipv6", "启用底层 IPv6", default = true)
        f.Toggle("bind_device", "绑定物理网卡", "关闭时由系统选择出站网卡")
        f.Toggle("disable_p2p", "禁用直连")
        f.Toggle("p2p_only", "仅使用直连")
        f.Toggle("lazy_p2p", "按需直连")
        f.Toggle("need_p2p", "请求建立直连")
        f.Toggle("prefer_peer_relay", "优先复用对端中继")
        f.Toggle("disable_tcp_hole_punching", "TCP 打洞", invert = true)
        f.Toggle("disable_udp_hole_punching", "UDP 打洞", invert = true)
        f.Toggle("disable_sym_hole_punching", "对称 NAT 打洞", invert = true)
        f.Toggle("disable_upnp", "UPnP 自动映射", invert = true)
    }
    Panel {
        Title("传输与纠错")
        Detail("TCP 流代理")
        Picker(
            listOf("关闭", "KCP", "QUIC"),
            when {
                f.bool("enable_kcp_proxy") -> 1
                f.bool("enable_quic_proxy") -> 2
                else -> 0
            },
        ) {
            f.set("enable_kcp_proxy", it == 1)
            f.set("enable_quic_proxy", it == 2)
        }
        f.Choice(
            "data_compress_algo",
            "数据压缩",
            listOf("None", "Lzo", "Zstd"),
            listOf("关闭", "LZO", "Zstd"),
        )
        f.Toggle("disable_kcp_input", "禁止 KCP 入站")
        f.Toggle("disable_quic_input", "禁止 QUIC 入站")
        f.Toggle("enable_udp_fec", "UDP 纠错")
        f.Toggle("enable_udp_fec_kcp", "KCP 纠错")
        f.Toggle("enable_udp_fec_quic", "QUIC 纠错")
        Detail("前向纠错需要双方支持，适合丢包链路，会增加带宽消耗。")
    }
    Panel {
        Title("运行参数")
        f.Toggle("multi_thread", "启用多线程", default = true)
        if (f.bool("multi_thread", true)) f.Number("multi_thread_count", "工作线程数", "2（默认）")
        f.Toggle("use_smoltcp", "用户态 TCP/IP 协议栈")
        Detail("本地代理模式自动启用用户态协议栈。")
    }
}

@Composable
fun Routing(c: Node, mode: Mode) {
    Panel {
        Title("路由与出口")
        Toggle("手动配置路由", c.json.has("routes"), "启用后仅使用指定的子网路由") {
            if (it) c.set("routes", JSONArray()) else c.clear("routes")
        }
        if (c.json.has("routes")) c.Multi("routes", "路由 · 每行一个 CIDR", "192.0.2.0/24")
        c.Multi("exit_nodes", "出口节点 · 每行一个虚拟 IP", "192.0.2.1")
        if (mode != Mode.VPN) Detail("通过出口节点接管默认路由需要系统 VPN 模式。")
        else Detail("填写出口节点会将默认 IPv4 流量交给该节点，务必确认其可信。")
        c.child("flags").Toggle("enable_exit_node", "允许本机作为出口节点", "允许其他节点通过本机访问外部网络")
        c.child("flags").Toggle("enable_udp_broadcast_relay", "转发 UDP 广播")
    }
    Panel {
        Title("共享本机子网")
        Detail("共享后，其他节点可通过本机访问此网段。请确认访问权限。")
        c.Collection("proxy_network", "子网", { JSONObject().put("cidr", "") }) { entry, _ ->
            entry.Input("cidr", "共享网段", "192.0.2.0/24", required = true)
            entry.Input("mapped_cidr", "映射网段 · 可选", "198.51.100.0/24")
            entry.Multi("allow", "允许列表 · 可选", "每行一条", emptyMeansDefault = true)
        }
    }
    Panel {
        Title("端口转发")
        c.Collection(
            "port_forward",
            "转发规则",
            { JSONObject().put("proto", "tcp").put("bind_addr", "127.0.0.1:8080") },
        ) { entry, _ ->
            entry.Choice("proto", "协议", listOf("tcp", "udp"), listOf("TCP", "UDP"))
            entry.Input("bind_addr", "绑定地址", "127.0.0.1:8080")
            entry.Input("dst_addr", "目标地址", "192.0.2.10:80")
            entry.Input("comment", "备注")
        }
    }
    Panel {
        Title("公网映射与发现")
        c.Multi("mapped_listeners", "映射监听地址", "tcp://public.example.org:11010")
        c.Multi("stun_servers", "UDP STUN 服务器", "留空使用默认值", emptyMeansDefault = true)
        c.Multi("tcp_stun_servers", "TCP STUN 服务器", "留空使用默认值", emptyMeansDefault = true)
        c.Multi("stun_servers_v6", "IPv6 STUN 服务器", "留空使用默认值", emptyMeansDefault = true)
    }
}

@Composable
fun Proxy(d: Draft, mode: Mode) {
    val c = d.root
    val enabled = c.json.has("socks5_proxy")
    Panel {
        Title("本地 SOCKS5")
        Toggle("同时提供代理", enabled, "在系统 VPN 或 Root 网卡模式下额外开放本机代理") {
            if (it) c.set("socks5_proxy", "socks5://127.0.0.1:${d.profile.port}")
            else c.clear("socks5_proxy")
        }
        val port = d.text["port"] ?: (c.json.socksPort() ?: d.profile.port).toString()
        Field("本机端口", port, "1080", number = true) { value ->
            if (value.length <= 5) {
                d.text["port"] = value
                d.profile = d.profile.copy(port = value.toIntOrNull() ?: 0)
                if (enabled) c.set("socks5_proxy", "socks5://127.0.0.1:$value")
            }
        }
        if (enabled || mode == Mode.PROXY) CopyText("127.0.0.1:$port")
        Detail("代理只监听回环地址，支持用户名和密码验证。用户名为 easytier，在「我的网络」中可以导出含认证的分流配置。")
        var reset by remember { mutableStateOf(false) }
        TextButton({ reset = true }) { Text("重置代理密码") }
        if (reset)
            Confirmation("重置代理密码？", "重连后旧的分流配置将失效，需要重新导出。", "重置", { reset = false }, true) {
                d.profile = d.profile.copy(proxyPassword = Network.newPassword())
                reset = false
            }
    }
    Panel {
        Title("无 TUN 入站服务")
        Detail("默认关闭本机 TCP 和 UDP 入站。仅在本地代理模式下生效，按原端口映射到 127.0.0.1。请只开放可信服务。")
        Field("允许 TCP 端口", d.profile.inboundTcp, "例如 8080, 8443") {
            d.profile = d.profile.copy(inboundTcp = it)
        }
        Field("允许 UDP 端口", d.profile.inboundUdp, "多个端口用逗号分隔") {
            d.profile = d.profile.copy(inboundUdp = it)
        }
        Detail("端口和本地代理密码仅保存在此设备，不随网络 TOML 导出。")
    }
}

@Composable
fun Relay(c: Node) {
    val f = c.child("flags")
    Panel {
        Title("中继策略")
        f.Toggle("private_mode", "私有模式", "限制其他网络借用本机中继")
        f.Toggle("disable_relay_data", "禁止转发数据")
        f.Toggle("relay_all_peer_rpc", "转发所有节点 RPC")
        f.Input("relay_network_whitelist", "允许中继的网络", "*")
        f.Toggle("disable_relay_kcp", "禁止中继 KCP")
        f.Toggle("disable_relay_quic", "禁止中继 QUIC")
        f.Toggle("enable_relay_foreign_network_kcp", "允许跨网络 KCP 中继")
        f.Toggle("enable_relay_foreign_network_quic", "允许跨网络 QUIC 中继")
    }
    Panel {
        Title("带宽限制")
        f.Number("foreign_relay_bps_limit", "跨网络中继上限 · B/s", "留空不限制")
        f.Number("instance_recv_bps_limit", "本网络接收上限 · B/s", "留空不限制")
    }
}

@Composable
fun Derp(c: Node) {
    val secure = c.child("secure_mode")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher =
        rememberLauncherForActivityResult(OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    try {
                        val peers =
                            withContext(Dispatchers.IO) {
                                derpPeers(readDocument(context, uri, 1024 * 1024))
                            }
                        val updated =
                            (c.lines("peer", "uri").linesOfValues() + peers)
                                .distinct()
                                .joinToString("\n")
                        c.list("peer", updated, "uri")
                        c.d.removeCache("peer")
                        secure.set("enabled", true)
                    } catch (_: Exception) {
                        c.d.error = "未找到有效的 DERP Map 节点，请检查 JSON 文件"
                    }
                }
        }
    Panel {
        Title("DERP 中继")
        secure.Toggle("enabled", "安全模式", "DERP 需要开启安全模式，两端配置需兼容。")
        Detail("导入会将 DERP 节点合并到初始节点列表并开启安全模式。只读取本机文件。")
        Action("导入 DERP Map", IconPath.IMPORT) { launcher.launch(arrayOf("*/*")) }
        c.Multi("peer", "初始节点 · 含 DERP", "derp://relay.example.org:443", "uri", 4)
    }
}

fun derpPeers(raw: String): List<String> {
    val root = JSONObject(raw)
    val regions = root.optJSONObject("Regions") ?: root.getJSONObject("regions")
    val result = linkedSetOf<String>()
    for (key in regions.keys()) {
        val region = regions.getJSONObject(key)
        val nodes = region.optJSONArray("Nodes") ?: region.getJSONArray("nodes")
        for (n in nodes.objects()) {
            if (n.optBoolean("STUNOnly") || n.optBoolean("stunOnly")) continue
            val host = n.str("HostName", n.str("hostName")).lowercase()
            val port =
                n.optInt("DERPPort", n.optInt("derpPort", 443)).let { if (it == 0) 443 else it }
            if (
                port !in 1..65535 ||
                    !host.matches(Regex("[a-z0-9.-]+")) ||
                    URI("derp://$host:$port").host == null
            )
                continue
            result += "derp://$host:$port"
        }
    }
    require(result.isNotEmpty() && result.size <= 128)
    return result.toList()
}
