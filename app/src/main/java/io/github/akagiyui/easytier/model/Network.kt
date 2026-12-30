package io.github.akagiyui.easytier.model

import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

enum class Mode(val title: String) {
    VPN("系统 VPN"),
    ROOT("Root 网卡"),
    PROXY("本地 SOCKS5"),
    EXTERNAL("VPN + 外部代理");

    val vpn
        get() = this == VPN || this == EXTERNAL
}

enum class Policy(val title: String) {
    SMART("智能省电"),
    ONLINE("始终在线"),
    IDLE("空闲断开"),
    CHARGING("仅充电时"),
}

enum class AppRule(val title: String) {
    ALL("全部应用"),
    INCLUDE("仅所选应用"),
    EXCLUDE("排除所选应用"),
}

enum class Theme(val title: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

fun JSONObject.str(key: String, fallback: String = "") =
    if (isNull(key)) fallback else optString(key, fallback)

fun JSONObject.obj(key: String) = optJSONObject(key) ?: JSONObject()

fun JSONObject.array(key: String) = optJSONArray(key) ?: JSONArray()

fun JSONArray.objects() = List(length()) { getJSONObject(it) }

fun JSONArray.strings() = List(length()) { getString(it) }

fun JSONObject.dup() = JSONObject(toString())

fun String.linesOfValues() =
    lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()

fun JSONObject.socksPort() =
    str("socks5_proxy").removeSuffix("/").substringAfterLast(':').toIntOrNull()

fun JSONObject.dhcp() = optBoolean("dhcp") || str("dhcp").contains('/')

fun JSONObject.dhcp6() = optBoolean("dhcpv6") || str("dhcpv6").contains('/')

fun JSONObject.label() =
    str("instance_name").ifBlank { obj("network_identity").str("network_name") }

data class Network(
    val id: String = UUID.randomUUID().toString(),
    val json: String,
    val revision: Long = 1L,
    val auto: Boolean = false,
    val wifi: Boolean = false,
    val minBattery: Int = 15,
    val policy: Policy = Policy.SMART,
    val idleMinutes: Int = 30,
    val port: Int = 1080,
    val proxyPassword: String = newPassword(),
    val inboundTcp: String = "",
    val inboundUdp: String = "",
) {
    val config
        get() = JSONObject(json)

    val name
        get() = config.label()

    val networkName
        get() = config.obj("network_identity").str("network_name")

    fun encode(): JSONObject =
        JSONObject()
            .put("id", id)
            .put("config", config)
            .put("revision", revision)
            .put("proxyPassword", proxyPassword)
            .put("inboundTcp", inboundTcp)
            .put("inboundUdp", inboundUdp)
            .put("auto", auto)
            .put("wifi", wifi)
            .put("battery", minBattery)
            .put("policy", policy.name)
            .put("idle", idleMinutes)
            .put("port", port)

    fun effectivePort(mode: Mode): Int? = config.socksPort() ?: port.takeIf { mode == Mode.PROXY }

    fun validate(mode: Mode) {
        val c = config
        val identity = c.obj("network_identity")
        require(name.isNotBlank() && name.length <= 80) { "请填写配置名称" }
        require(networkName.isNotBlank() && networkName.toByteArray().size <= 128) {
            "网络名称不能为空，最多 128 字节"
        }
        require(
            identity.str("network_secret").isNotBlank() ||
                c.obj("secure_mode").optBoolean("enabled"),
        ) {
            "请填写网络密钥，或在安全模式下使用凭据"
        }
        require(c.str("hostname").toByteArray().size in 1..63) { "设备名称需要 1–63 字节" }
        require(c.dhcp() || c.str("ipv4").isNotBlank() || c.str("ipv6").isNotBlank() || c.dhcp6()) {
            "请填写虚拟地址，或开启自动分配"
        }
        require(!(c.dhcp() && c.str("ipv4").isNotEmpty())) { "自动分配与固定 IPv4 地址只能选择一项" }
        require(!(c.dhcp6() && c.str("ipv6").isNotEmpty())) { "自动分配与固定 IPv6 地址只能选择一项" }
        val ipv4 = c.str("ipv4")
        if (ipv4.isNotBlank()) {
            require(
                ipv4Range(ipv4) != null &&
                    canonicalCidr(ipv4) != null &&
                    ipv4.substringBefore('.').toInt() in 1..223 &&
                    !ipv4.startsWith("127.") &&
                    !ipv4.endsWith("/0"),
            ) {
                "请填写有效的虚拟 IPv4 地址"
            }
        }
        val ipv6 = c.str("ipv6")
        if (ipv6.isNotBlank()) {
            require(':' in ipv6 && canonicalCidr(ipv6) != null && !ipv6.endsWith("/0")) {
                "请填写有效的虚拟 IPv6 地址"
            }
            val host = java.net.InetAddress.getByName(ipv6.substringBefore('/'))
            require(
                !host.isLoopbackAddress && !host.isAnyLocalAddress && !host.isMulticastAddress,
            ) {
                "此 IPv6 地址无法用于组网"
            }
        }
        if (ipv6.isNotBlank() || c.dhcp6() || mode == Mode.EXTERNAL) {
            require(c.obj("flags").optInt("mtu", 1380) >= 1280) { "IPv6 或外部代理需要至少 1280 的 MTU" }
        }
        require(c.array("peer").length() <= 128 && c.array("listeners").length() <= 32) {
            "最多 128 个对端和 32 个监听地址"
        }
        require(c.array("peer").length() + c.array("listeners").length() > 0) { "至少添加一个初始节点或监听地址" }
        require(port in 1024..65535) { "本地代理端口必须为 1024–65535" }
        require(minBattery in 0..80 && idleMinutes in 1..1440) { "检查电量阈值与空闲时长" }
        require(json.toByteArray().size <= 128 * 1024) { "单份配置不能超过 128 KiB" }
        require(proxyPassword.matches(Regex("[A-Za-z0-9_-]{16,128}"))) { "请重新生成代理密码" }
        val tcp = servicePorts(inboundTcp)
        servicePorts(inboundUdp)
        require(effectivePort(mode) !in tcp) { "不允许将代理端口作为入站服务" }
        require(mode == Mode.VPN || c.array("exit_nodes").length() == 0) { "出口节点仅可在标准系统 VPN 模式下使用" }
        val bindings = bindings(mode)
        for (i in bindings.indices) {
            require(bindings.drop(i + 1).none { it.conflicts(bindings[i]) }) {
                "此配置中有重复的端口 ${bindings[i].port}"
            }
        }
    }

    fun conflicts(other: Network, mode: Mode): String? {
        if (other.id == id) return null
        val occupied = other.bindings(mode)
        bindings(mode)
            .firstOrNull { a -> occupied.any(a::conflicts) }
            ?.let {
                return "端口 ${it.port} 已由「${other.name}」使用"
            }
        if (mode == Mode.PROXY) return null
        val a = config
        val b = other.config
        if (a.array("exit_nodes").length() > 0 && b.array("exit_nodes").length() > 0) {
            return "「${other.name}」已设置出口节点"
        }
        val va = a.str("ipv6")
        val vb = b.str("ipv6")
        if (va.isNotBlank() && vb.isNotBlank()) {
            val prefix =
                minOf(va.substringAfter('/', "128").toInt(), vb.substringAfter('/', "128").toInt())
            if (
                canonicalCidr(va.substringBefore('/') + "/$prefix") ==
                    canonicalCidr(vb.substringBefore('/') + "/$prefix")
            ) {
                return "与「${other.name}」的 IPv6 网段重叠"
            }
        }
        val aRange = ipv4Range(a.str("ipv4")) ?: return null
        val bRange = ipv4Range(b.str("ipv4")) ?: return null
        if (aRange.first <= bRange.last && bRange.first <= aRange.last)
            return "与「${other.name}」的虚拟网段重叠"
        return null
    }

    private fun bindings(mode: Mode): List<Binding> = buildList {
        val c = config
        c.array("listeners").strings().forEach { address ->
            val url = runCatching { URI(address) }.getOrNull()
            require(
                url != null &&
                    url.scheme in setOf("tcp", "udp", "wg", "ws", "wss", "quic") &&
                    url.host != null &&
                    url.port in 0..65535 &&
                    url.userInfo == null,
            ) {
                "监听地址应为协议、IP 和端口"
            }
            if (url.port > 0)
                add(Binding(url.host, url.port, url.scheme in setOf("tcp", "ws", "wss")))
        }
        effectivePort(mode)?.let { add(Binding("127.0.0.1", it, true)) }
        c.array("port_forward").objects().forEach { f ->
            add(Binding.parse(f.str("bind_addr"), f.str("proto").lowercase() == "tcp"))
        }
        c.optJSONObject("vpn_portal_config")
            ?.takeIf { it.optBoolean("enabled", true) }
            ?.let {
                add(Binding.parse(it.str("wireguard_listen"), false))
            }
    }

    companion object {
        fun newPassword(): String =
            Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(
                    ByteArray(24).also { SecureRandom().nextBytes(it) },
                )

        fun servicePorts(text: String): List<Int> {
            val list =
                text
                    .split(Regex("[,，\\s]+"))
                    .filter { it.isNotBlank() }
                    .map {
                        val port = it.toIntOrNull()
                        require(port != null && port in 1..65535) { "允许访问的服务端口需在 1–65535 之间" }
                        port
                    }
                    .distinct()
            require(list.size <= 64) { "每个协议最多开放 64 个端口" }
            return list
        }

        fun decode(o: JSONObject) =
            Network(
                id = UUID.fromString(o.getString("id")).toString(),
                json = o.getJSONObject("config").toString(),
                revision = o.getLong("revision"),
                auto = o.optBoolean("auto"),
                wifi = o.optBoolean("wifi"),
                minBattery = o.optInt("battery", 15),
                policy = Policy.valueOf(o.getString("policy")),
                idleMinutes = o.optInt("idle", 30),
                port = o.getInt("port"),
                proxyPassword = o.getString("proxyPassword"),
                inboundTcp = o.str("inboundTcp"),
                inboundUdp = o.str("inboundUdp"),
            )

        fun fresh(device: String, others: List<Network>): Network {
            val used = others.flatMap { it.bindings(Mode.PROXY) }.mapTo(mutableSetOf()) { it.port }
            val listen = (11010..65535).first { it !in used }
            val proxy = (1080..65535).first { it !in used && it != listen }
            val c =
                JSONObject()
                    .put("hostname", device.take(40).ifBlank { "Android" })
                    .put("instance_name", "")
                    .put("dhcp", true)
                    .put(
                        "network_identity",
                        JSONObject().put("network_name", "").put("network_secret", ""),
                    )
                    .put(
                        "listeners",
                        JSONArray(listOf("tcp://0.0.0.0:$listen", "udp://0.0.0.0:$listen")),
                    )
                    .put("peer", JSONArray())
                    .put(
                        "flags",
                        JSONObject()
                            .put("bind_device", false)
                            .put("disable_upnp", true)
                            .put("disable_tcp_hole_punching", true)
                            .put("multi_thread", true)
                            .put("multi_thread_count", 2)
                            .put("mtu", 1380),
                    )
            return Network(json = c.toString(), port = proxy)
        }
    }
}

data class Uplink(
    val app: String = "",
    val port: Int = 2080,
    val user: String = "",
    val password: String = "",
    val dns: String = "1.1.1.1",
) {
    fun encode() =
        JSONObject()
            .put("app", app)
            .put("port", port)
            .put("user", user)
            .put("password", password)
            .put("dns", dns)

    fun validate() {
        require(app.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { "请选择提供本机 SOCKS5 的应用" }
        require(port in 1024..65535) { "请输入有效的代理端口" }
        require(
            user.isEmpty() == password.isEmpty() &&
                user.toByteArray().size <= 127 &&
                password.toByteArray().size <= 127 &&
                (user + password).none(Char::isISOControl),
        ) {
            "外部代理用户名和密码需同时填写或留空，最多 127 字节"
        }
        require(
            dns.split('.').size == 4 &&
                dns.split('.').all { it.toIntOrNull() in 0..255 && it.length <= 3 } &&
                dns.substringBefore('.').toInt() !in listOf(0, 127) &&
                dns.substringBefore('.').toInt() < 224,
        ) {
            "DNS 需要有效的 IPv4 地址"
        }
    }

    companion object {
        fun decode(o: JSONObject) =
            Uplink(
                o.str("app"),
                o.optInt("port", 2080),
                o.str("user"),
                o.str("password"),
                o.str("dns", "1.1.1.1"),
            )
    }
}

data class Settings(
    val networks: List<Network> = emptyList(),
    val mode: Mode = Mode.VPN,
    val onBoot: Boolean = false,
    val theme: Theme = Theme.SYSTEM,
    val appRule: AppRule = AppRule.ALL,
    val apps: Set<String> = emptySet(),
    val uplink: Uplink = Uplink(),
) {
    fun encode() =
        JSONObject()
            .put("schema", 1)
            .put("networks", JSONArray(networks.map { it.encode() }))
            .put("mode", mode.name)
            .put("onBoot", onBoot)
            .put("theme", theme.name)
            .put("uplink", uplink.encode())
            .put("appRule", appRule.name)
            .put("apps", JSONArray(apps.toList()))
            .toString()

    fun find(id: String) = networks.firstOrNull { it.id == id }

    fun save(p: Network): Settings {
        p.validate(mode)
        require(networks.none { it.id != p.id && it.name == p.name }) { "配置名称已使用" }
        val next =
            if (find(p.id) != null)
                networks.map {
                    if (it.id == p.id)
                        p.copy(
                            revision =
                                it.revision +
                                    if (
                                        it.json != p.json ||
                                            it.port != p.port ||
                                            it.proxyPassword != p.proxyPassword ||
                                            it.inboundTcp != p.inboundTcp ||
                                            it.inboundUdp != p.inboundUdp
                                    )
                                        1
                                    else 0,
                        )
                    else it
                }
            else networks + p
        require(next.size <= 64) { "最多保存 64 份配置" }
        return copy(networks = next)
    }

    companion object {
        fun decode(text: String): Settings =
            JSONObject(text).let {
                require(it.getInt("schema") == 1)
                Settings(
                    it.getJSONArray("networks").objects().map(Network::decode),
                    Mode.valueOf(it.getString("mode")),
                    it.optBoolean("onBoot"),
                    Theme.valueOf(it.getString("theme")),
                    AppRule.valueOf(it.getString("appRule")),
                    it.getJSONArray("apps").strings().toSet(),
                    Uplink.decode(it.obj("uplink")),
                )
            }
    }
}

private data class Binding(val host: String, val port: Int, val tcp: Boolean) {
    val wildcard
        get() = host in setOf("0.0.0.0", "::", "[::]")

    fun conflicts(b: Binding) =
        tcp == b.tcp && port == b.port && (wildcard || b.wildcard || host == b.host)

    companion object {
        fun parse(s: String, tcp: Boolean): Binding {
            val addr = runCatching { URI("tcp://$s") }.getOrNull()
            require(addr?.host != null && addr.port in 1..65535) { "请填写完整的绑定地址和端口" }
            return Binding(addr!!.host, addr.port, tcp)
        }
    }
}

internal fun ipv4Range(cidr: String): LongRange? {
    if (cidr.isBlank()) return null
    if (!cidr.matches(Regex("""(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?:/[0-9]{1,2})?"""))) return null
    val octets = cidr.substringBefore('/').split('.').map { it.toIntOrNull() ?: return null }
    if (octets.size != 4 || octets.any { it !in 0..255 }) return null
    val bits =
        (cidr.substringAfter('/', "24").toIntOrNull() ?: return null).takeUnless { it == 32 } ?: 24
    if (bits !in 0..32) return null
    val ip = octets.fold(0L) { v, o -> (v shl 8) + o }
    val size = 1L shl (32 - bits)
    val start = ip and -size
    return start until (start + size)
}
