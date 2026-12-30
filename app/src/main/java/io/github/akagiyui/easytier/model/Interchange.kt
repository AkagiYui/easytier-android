package io.github.akagiyui.easytier.model

import java.net.Inet6Address
import java.net.InetAddress
import org.json.JSONArray
import org.json.JSONObject

/** Never export a network secret to a third-party proxy. */
fun Network.ranges(ip: String = "", learned: List<String> = emptyList()): Set<String> {
    val c = config
    val ranges = linkedSetOf<String>()
    for (item in listOf(ip.ifBlank { c.str("ipv4") }) + c.array("routes").strings() + learned) {
        val net = canonicalCidr(item) ?: continue
        if (net.endsWith("/0") || net.contains(':')) continue
        ranges += net
    }
    return ranges
}

fun Network.singBox(ip: String = "", learned: List<String> = emptyList()): String {
    val port = effectivePort(Mode.PROXY)!!
    val tag = "EasyTier-$port"
    val outbound =
        JSONObject()
            .put("type", "socks")
            .put("tag", tag)
            .put("version", "5")
            .put("server", "127.0.0.1")
            .put("server_port", port)
            .put("username", "easytier")
            .put("password", proxyPassword)
    val ranges = ranges(ip, learned)
    val outbounds =
        JSONArray().put(JSONObject().put("type", "direct").put("tag", "direct")).put(outbound)
    val rules = JSONArray()
    if (ranges.isNotEmpty())
        rules.put(JSONObject().put("ip_cidr", JSONArray(ranges)).put("outbound", tag))
    return JSONObject()
        .put("outbounds", outbounds)
        .put("route", JSONObject().put("rules", rules).put("final", "direct"))
        .toString(2)
}

fun Network.socksUri(): String =
    "socks5://easytier:$proxyPassword@127.0.0.1:${effectivePort(Mode.PROXY)}"

fun Network.mihomo(ip: String = "", learned: List<String> = emptyList()): String {
    val ranges = ranges(ip, learned)
    val local = effectivePort(Mode.PROXY)!!
    val name = "EasyTier-$local"
    return buildString {
        appendLine("mode: rule")
        appendLine("proxies:")
        appendLine("  - name: $name")
        appendLine("    type: socks5")
        appendLine("    server: 127.0.0.1")
        appendLine("    port: $local")
        appendLine("    username: easytier")
        appendLine("    password: '$proxyPassword'")
        appendLine("    udp: true")
        appendLine("rules:")
        for (range in ranges) {
            val type = "IP-CIDR"
            appendLine("  - $type,$range,$name,no-resolve")
        }
        if (ranges.isEmpty()) appendLine("  # Add your EasyTier CIDR here before MATCH.")
        appendLine("  - MATCH,DIRECT")
    }
}

internal fun canonicalCidr(input: String): String? {
    val raw = input.substringBefore('/')
    val v6 = ':' in raw
    if (!raw.matches(Regex("[a-fA-F0-9:.]{2,45}"))) return null
    if (!v6 && (raw.split('.').size != 4 || raw.split('.').any { it.toIntOrNull() !in 0..255 }))
        return null
    val addr = runCatching { InetAddress.getByName(raw) }.getOrNull() ?: return null
    if (v6 != (addr is Inet6Address)) return null
    val data = addr.address
    val prefix = input.substringAfter('/', if (v6) "64" else "24").toIntOrNull() ?: return null
    if (prefix !in 0..data.size * 8) return null
    data.indices.forEach { i ->
        val bits = (prefix - i * 8).coerceIn(0, 8)
        data[i] = (data[i].toInt() and (0xff shl (8 - bits))).toByte()
    }
    return InetAddress.getByAddress(data).hostAddress?.let { "$it/$prefix" }
}
