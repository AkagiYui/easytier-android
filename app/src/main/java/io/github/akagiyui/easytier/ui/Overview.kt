package io.github.akagiyui.easytier.ui

import android.os.SystemClock
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import java.util.Locale
import kotlin.math.*

private val Violet = Color(0xff4954df)
private val Aqua = Color(0xff53eed0)
private val Mist = Color(0xffdfe5ff)

@Composable
fun Overview(
    vm: AppModel,
    connect: (String, String) -> Unit,
    add: () -> Unit,
    import: () -> Unit,
    manage: () -> Unit,
    onPeers: (String) -> Unit,
) {
    val rows = vm.snapshot.rows
    val nets = vm.settings.networks
    var filter by rememberSaveable { mutableStateOf("") }
    val selected = filter.takeIf { it in rows && rows.size > 1 }.orEmpty()
    val visible = rows.values.filter { selected == "" || selected == it.id }
    val ready = visible.filter { it.ready }
    val history = vm.history.list(selected)
    val active = nets.filter { p -> visible.any { p.id == it.id } }
    val offline = nets.filterNot { it.id in rows }
    val points = history.lastOrNull()
    var minutes by rememberSaveable { mutableIntStateOf(5) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = listPadding,
        verticalArrangement = listSpacing,
    ) {
        if (rows.size > 1)
            item {
                val ids = listOf("") + rows.keys
                Picker(
                    ids.map { id -> vm.settings.find(id)?.name ?: "全部网络" },
                    ids.indexOf(selected),
                ) {
                    filter = ids[it]
                }
            }
        item {
            Summary(ready, visible.size, points, if (visible.isNotEmpty()) "正在准备连接" else "未连接") {
                onPeers(selected)
            }
        }
        if (nets.isEmpty()) item { NewNetwork(add, import) }
        if (active.isNotEmpty()) {
            item { Section("当前连接") { TextButton(onClick = manage) { Text("管理网络") } } }
            items(active, key = { it.id }) { n ->
                val row = rows.getValue(n.id)
                Panel {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Title(n.name)
                            Detail(
                                "${row.count} 个节点 · ${row.state}",
                                tint = if (row.ready) positive else muted,
                            )
                        }
                        IconButton({ onPeers(n.id) }) {
                            Glyph(IconPath.PEERS, tint = color.primary, label = "查看节点")
                        }
                        IconButton({ vm.send(Protocol.STOP, n.id) }) {
                            Glyph(IconPath.POWER, tint = color.error, label = "断开网络")
                        }
                    }
                    val ip = listOf(row.ip, row.ipv6).filter { it.isNotBlank() }
                    if (ip.isNotEmpty()) ip.forEach { CopyText(it) }
                    if (row.proxy > 0) CopyText("127.0.0.1:${row.proxy}")
                    if (row.ready) {
                        HorizontalDivider(color = color.outlineVariant)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Detail("↓ ${bytes(row.rx)}")
                            Detail("↑ ${bytes(row.tx)}")
                            val time =
                                ((SystemClock.elapsedRealtime() - row.started) / 1000)
                                    .coerceAtLeast(0)
                            Spacer(Modifier.weight(1f))
                            Detail(
                                "%02d:%02d:%02d"
                                    .format(Locale.ROOT, time / 3600, time / 60 % 60, time % 60),
                            )
                        }
                    }
                }
            }
        }
        if (ready.isNotEmpty() && history.isNotEmpty()) {
            item {
                Section("网络统计") {
                    val choices = listOf(1, 5, 15)
                    choices.forEach { m ->
                        val primary = m == minutes
                        Text(
                            "${m} 分钟",
                            Modifier.clip(smallCorners)
                                .background(
                                    if (primary) color.primaryContainer else Color.Transparent,
                                )
                                .clickable { minutes = m }
                                .padding(10.dp),
                            color = if (primary) color.primary else muted,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
            item {
                val values =
                    remember(history, minutes) {
                        history.takeLastWhile { it.time >= history.last().time - minutes * 60000L }
                    }
                Chart("收发速率", values, minutes, "接收", "发送", { it.rx }, { it.tx }) {
                    bytes(it) + "/s"
                }
            }
            item {
                val values = history.takeLastWhile {
                    it.time >= history.last().time - minutes * 60000L
                }
                Chart(
                    "节点数量",
                    values,
                    minutes,
                    "在线",
                    "直连",
                    { it.peers.toDouble() },
                    { it.direct.toDouble() },
                ) {
                    it.toInt().toString()
                }
            }
            item {
                val values = history.takeLastWhile {
                    it.time >= history.last().time - minutes * 60000L
                }
                Chart("节点延迟", values, minutes, "平均", a = { it.latency }, line = positive) {
                    metric(it, " ms")
                }
            }
            item {
                val values = history.takeLastWhile {
                    it.time >= history.last().time - minutes * 60000L
                }
                Chart("节点丢包率", values, minutes, "平均", a = { it.loss }, line = Color(0xffe28545)) {
                    metric(it, "%")
                }
            }
            item { Detail("仅统计有读数的连接，保留前台最近 15 分钟的采样。") }
        }
        if (offline.isNotEmpty() && selected.isBlank()) {
            item { Section("快速连接") { TextButton(onClick = manage) { Text("我的网络") } } }
            items(offline, key = { it.id }) { n ->
                Panel {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Title(n.name)
                            Detail(n.policy.title)
                        }
                        Action("连接", IconPath.POWER, vm.connected) { connect(Protocol.START, n.id) }
                    }
                    vm.snapshot.errors[n.id]?.let { Detail(it, tint = color.error) }
                }
            }
        }
    }
}

@Composable
private fun Summary(
    rows: List<Running>,
    total: Int,
    point: Point?,
    empty: String,
    details: () -> Unit,
) {
    val active = rows.isNotEmpty()
    val headline = if (active) "${rows.size} 个网络运行中" else empty
    val start = if (active) Color(0xff3036af) else Color(0xff363c94)
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(start, Violet, Color(0xff6378f3)))),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val r = min(w, h)
            for (i in 0..4) drawCircle(
                Color.White.copy(.09f),
                r * (.39f + i * .105f),
                Offset(w * .98f, -h * .07f),
                style = Stroke(1.dp.toPx()),
            )
            val nodes =
                listOf(
                    Offset(w * .65f, h * .08f),
                    Offset(w * .765f, h * .41f),
                    Offset(w * .92f, h * .23f),
                    Offset(w * 1.06f, h * .37f),
                )
            nodes.zipWithNext().forEach { (a, b) ->
                drawLine(Color.White.copy(.28f), a, b, 1.5.dp.toPx())
            }
            nodes.forEach { drawCircle(Color.White.copy(.62f), 3.dp.toPx(), it) }
            drawCircle(if (active) Aqua else Mist, 4.dp.toPx(), nodes[1])
        }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Box(Modifier.size(9.dp).background(if (active) Aqua else Mist, CircleShape))
                    Title(headline, size = 21.sp)
                }
                if (active) {
                    Row(
                        Modifier.clip(smallCorners).clickable(onClick = details),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Detail(
                            "在线节点 ${rows.sumOf{it.count}}    直连 ${point?.direct ?: 0}",
                            tint = Mist,
                        )
                        Glyph(IconPath.ARROW, 16.dp, Mist)
                    }
                } else
                    Detail(if (total == 0) "连接网络后，在这里查看流量和节点状态。" else "等待网络就绪或满足连接条件", tint = Mist)
                HorizontalDivider(color = Color.White.copy(.21f))
                Row(Modifier.fillMaxWidth()) {
                    listOf("接收" to (point?.rx ?: 0.0), "发送" to (point?.tx ?: 0.0)).forEachIndexed {
                        i,
                        (label, rate) ->
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Glyph(
                                    if (i == 0) IconPath.RX else IconPath.TX,
                                    17.dp,
                                    if (i == 0) Aqua else Mist,
                                )
                                Detail(label, tint = Mist)
                            }
                            Title(if (active) bytes(rate) + "/s" else "—", size = 19.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Chart(
    title: String,
    data: List<Point>,
    minutes: Int,
    label: String,
    label2: String? = null,
    a: (Point) -> Double?,
    b: ((Point) -> Double?)? = null,
    line: Color = color.primary,
    format: (Double) -> String,
) {
    val now = data.last().time
    val duration = minutes * 60000L
    val start = now - duration
    val maxValue = data.maxOf { max(a(it) ?: 0.0, b?.invoke(it) ?: 0.0) }
    val limit by
        animateFloatAsState(
            maxValue.coerceAtLeast(1.0).toFloat(),
            tween(350),
            label = "chart scale",
        )
    val entry = remember { Animatable(1f) }
    LaunchedEffect(now) {
        entry.snapTo(0f)
        entry.animateTo(1f, tween(350))
    }
    val tick = color.outlineVariant
    val second = positive
    var pointer by remember { mutableStateOf<Float?>(null) }
    val focus = pointer?.let { ratio ->
        data.minByOrNull { abs(it.time - start - ratio * duration) }
    }
    val latest = data.last()
    fun reading(p: Point, f: (Point) -> Double?) = f(p)?.let(format) ?: "—"
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Title(title, Modifier.weight(1f), 16.sp)
            Detail(
                "峰值 " + if (maxValue > 0 || data.any { a(it) != null }) format(maxValue) else "—",
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                "$label  ${reading(latest,a)}",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = line,
            )
            if (b != null)
                Text(
                    "$label2  ${reading(latest,b)}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = second,
                )
        }
        BoxWithConstraints(Modifier.fillMaxWidth().height(112.dp)) {
            val width = maxWidth
            Canvas(
                Modifier.matchParentSize().pointerInput(minutes) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pointer = (down.position.x / size.width).coerceIn(0f, 1f)
                        try {
                            while (true) {
                                val change =
                                    awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                        ?: break
                                if (!change.pressed || change.isConsumed) break
                                val dist = change.position - down.position
                                if (
                                    abs(dist.x) > viewConfiguration.touchSlop &&
                                        abs(dist.x) > abs(dist.y)
                                )
                                    change.consume()
                                pointer = (change.position.x / size.width).coerceIn(0f, 1f)
                            }
                        } finally {
                            pointer = null
                        }
                    }
                },
            ) {
                fun x(p: Point) = ((p.time - start).toFloat() / duration) * size.width
                val base = size.height - 3.dp.toPx()
                for (i in 0..3) drawLine(
                    tick,
                    Offset(0f, base * i / 3),
                    Offset(size.width, base * i / 3),
                    1.dp.toPx(),
                )
                fun curve(tint: Color, f: (Point) -> Double?) {
                    val path = Path()
                    var startX = 0f
                    var prev: Point? = null
                    var tail = Offset.Zero
                    fun finish() {
                        if (prev == null) return
                        drawPath(
                            path,
                            tint,
                            style =
                                Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                        path.lineTo(tail.x, base)
                        path.lineTo(startX, base)
                        path.close()
                        drawPath(
                            path,
                            Brush.verticalGradient(listOf(tint.copy(.24f), tint.copy(.025f))),
                        )
                        drawCircle(tint, 2.5.dp.toPx(), tail)
                        prev = null
                        path.reset()
                    }
                    for (p in data) {
                        val v = f(p)
                        if (prev != null && p.time - prev!!.time > 15000L) finish()
                        if (v == null) {
                            finish()
                            continue
                        }
                        val recent = if (p == latest) prev?.let(f) ?: v else v
                        val eased = recent + (v - recent) * entry.value
                        val y =
                            base - (base - 5.dp.toPx()) * (eased / limit).toFloat().coerceIn(0f, 1f)
                        tail = Offset(x(p), y)
                        if (prev == null) {
                            startX = tail.x
                            path.moveTo(tail.x, y)
                        } else path.lineTo(tail.x, y)
                        prev = p
                    }
                    finish()
                }
                curve(line, a)
                if (b != null) curve(second, b)
                if (focus != null)
                    drawLine(line, Offset(x(focus), 0f), Offset(x(focus), base), 1.dp.toPx())
            }
            if (focus != null) {
                val right = (focus.time - start) > duration / 2
                val position = ((focus.time - start).toFloat() / duration) * width.value
                Surface(
                    Modifier.offset(
                            x =
                                (if (right) position - 157 else position + 6)
                                    .coerceIn(0f, (width.value - 150).coerceAtLeast(0f))
                                    .dp,
                        )
                        .widthIn(max = 150.dp),
                    color = color.onSurface,
                    contentColor = color.surface,
                    shape = smallCorners,
                ) {
                    Column(Modifier.padding(9.dp)) {
                        Text("${(now-focus.time)/1000} 秒前", fontSize = 11.sp)
                        Text("$label  ${reading(focus,a)}", fontSize = 12.sp)
                        if (b != null) Text("$label2  ${reading(focus,b)}", fontSize = 12.sp)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Detail("$minutes 分钟前")
            Detail("现在")
        }
    }
}
