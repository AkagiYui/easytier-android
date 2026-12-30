package io.github.akagiyui.easytier.model

import java.util.Locale
import org.json.JSONObject

data class Link(val protocol: String, val remote: String, val local: String, val preferred: Boolean)

data class Peer(
    val id: String,
    val host: String,
    val ip: String,
    val ipv6: String,
    val hops: Int,
    val nextHop: String,
    val latency: Double?,
    val loss: Double?,
    val rx: Long,
    val tx: Long,
    val version: String,
    val nat: String,
    val links: List<Link>,
    val subnets: List<String>,
) {
    val direct
        get() = hops == 1

    val address
        get() = ip.ifBlank { ipv6 }

    val protocol
        get() = links.map { it.protocol.uppercase() }.distinct().joinToString(" · ")

    fun matches(search: String) =
        listOf(id, host, ip, ipv6, protocol, version, nat).any { it.contains(search, true) } ||
            links.any { it.remote.contains(search, true) } ||
            subnets.any { it.contains(search, true) }

    companion object {
        fun decode(o: JSONObject) =
            Peer(
                o.str("id"),
                o.str("hostname").ifBlank { "未命名设备" },
                o.str("ip"),
                o.str("ipv6"),
                o.optInt("cost"),
                o.str("nextHop"),
                o.optDouble("latency").takeIf { it.isFinite() },
                o.optDouble("loss").takeIf { it.isFinite() },
                o.optLong("rx"),
                o.optLong("tx"),
                o.str("version"),
                o.str("nat"),
                o.array("links")
                    .objects()
                    .map {
                        Link(
                            it.str("protocol"),
                            it.str("remote"),
                            it.str("local"),
                            it.optBoolean("preferred"),
                        )
                    }
                    .sortedByDescending { it.preferred },
                o.array("subnets").strings(),
            )
    }
}

data class Running(
    val id: String,
    val revision: Long,
    val started: Long,
    val status: String,
    val paused: String,
    val attached: Boolean,
    val ip: String,
    val ipv6: String,
    val stage: Int,
    val proxy: Int,
    val localId: String,
    val count: Int,
    val peers: List<Peer>,
) {
    val ready
        get() = status == "Running" && attached && paused.isEmpty()

    val state
        get() =
            when {
                paused.isNotBlank() -> paused
                !ready -> if (status == "Running" && !attached) "等待地址" else "正在启动"
                stage == 2 -> "深度省电"
                stage == 1 -> "轻度省电"
                else -> "运行中"
            }

    val rx
        get() = peers.sumOf { it.rx }

    val tx
        get() = peers.sumOf { it.tx }

    companion object {
        fun decode(o: JSONObject) =
            Running(
                o.str("id"),
                o.optLong("revision"),
                o.optLong("since"),
                o.str("state"),
                o.str("pause"),
                o.optBoolean("attached"),
                o.str("ip"),
                o.str("ipv6"),
                o.optInt("stage"),
                o.optInt("proxy"),
                o.str("peerId"),
                o.obj("peers").optInt("count"),
                o.obj("peers").array("items").objects().map(Peer::decode),
            )
    }
}

data class Entry(val time: Long, val id: String, val level: String, val text: String)

data class Snapshot(
    val time: Long = 0,
    val rows: Map<String, Running> = emptyMap(),
    val errors: Map<String, String> = emptyMap(),
    val events: List<Entry> = emptyList(),
) {
    companion object {
        fun decode(text: String): Snapshot {
            val o = JSONObject(text)
            val errors = o.obj("errors")
            return Snapshot(
                o.optLong("time"),
                o.array("rows").objects().map(Running::decode).associateBy { it.id },
                errors.keys().asSequence().associateWith { errors.str(it) },
                o.array("events")
                    .objects()
                    .map {
                        Entry(it.optLong("at"), it.str("id"), it.str("level"), it.str("message"))
                    }
                    .reversed(),
            )
        }
    }
}

data class Point(
    val time: Long,
    val rx: Double,
    val tx: Double,
    val peers: Int,
    val direct: Int,
    val latency: Double?,
    val loss: Double?,
)

class History {
    private var prev = Snapshot()
    private val samples = mutableMapOf<String, List<Point>>()

    fun list(id: String) = samples[id].orEmpty()

    fun update(s: Snapshot) {
        if (s.time <= prev.time && s.rows.isNotEmpty()) return
        val rows = s.rows.values.filter { it.ready }
        val keys = rows.map { it.id } + if (rows.isNotEmpty()) listOf("") else emptyList()
        samples.keys.retainAll(keys.toSet())
        val dt = (s.time - prev.time) / 1000.0
        for (key in keys) {
            val active = rows.filter { key == "" || it.id == key }
            var rx = 0L
            var tx = 0L
            if (key.isNotBlank() && prev.rows[key]?.started != s.rows[key]?.started)
                samples.remove(key)
            for (row in active) {
                val old =
                    prev.rows[row.id]
                        ?.takeIf { it.started == row.started }
                        ?.peers
                        ?.associateBy { it.id } ?: continue
                row.peers.forEach { peer ->
                    old[peer.id]?.let {
                        rx += (peer.rx - it.rx).coerceAtLeast(0)
                        tx += (peer.tx - it.tx).coerceAtLeast(0)
                    }
                }
            }
            val peers = active.flatMap { it.peers }
            val point =
                Point(
                    s.time,
                    if (dt in 0.1..15.0) rx / dt else 0.0,
                    if (dt in 0.1..15.0) tx / dt else 0.0,
                    active.sumOf { it.count },
                    peers.count { it.direct },
                    peers.mapNotNull { it.latency }.average().takeIf(Double::isFinite),
                    peers.mapNotNull { it.loss }.average().takeIf(Double::isFinite),
                )
            samples[key] =
                (samples[key].orEmpty().dropWhile { s.time - it.time > 900_000 } + point).takeLast(
                    480,
                )
        }
        prev = s
    }
}

fun bytes(v: Number): String {
    var x = v.toDouble()
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var i = 0
    while (x >= 1024 && i < units.lastIndex) {
        x /= 1024
        i++
    }
    return (if (x >= 100 || i == 0) "%.0f" else "%.1f").format(Locale.ROOT, x) + " " + units[i]
}

fun metric(d: Double?, unit: String) = d?.let { "%.1f".format(Locale.ROOT, it) + unit } ?: "—"
