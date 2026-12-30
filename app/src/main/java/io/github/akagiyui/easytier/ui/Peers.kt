package io.github.akagiyui.easytier.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun Search(value: String, hint: String, onValue: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        leadingIcon = { Glyph(IconPath.SEARCH, tint = muted) },
        placeholder = { Detail(hint) },
        trailingIcon =
            if (value.isNotEmpty()) {
                { Symbol(IconPath.CLOSE, "清空搜索") { onValue("") } }
            } else null,
        shape = RoundedCornerShape(16.dp),
        colors =
            OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = color.surface,
                unfocusedBorderColor = color.outlineVariant,
                focusedContainerColor = color.surface,
            ),
    )
}

@Composable
fun Peers(vm: AppModel, network: String, select: (String) -> Unit) {
    val context = LocalContext.current
    var q by rememberSaveable { mutableStateOf("") }
    val rows = vm.snapshot.rows.values.filter { it.ready }
    val selected = network.takeIf { id -> rows.any { it.id == id } }.orEmpty()
    val visible = rows.filter { selected.isBlank() || it.id == selected }
    val groups = visible.associateWith { it.peers.filter { peer -> peer.matches(q.trim()) } }
    val devices by
        produceState(initialValue = emptyMap<String, String>(), key1 = vm.snapshot.time) {
            value =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    interfaces(context)
                }
        }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = listPadding,
        verticalArrangement = listSpacing,
    ) {
        if (rows.isEmpty()) item { Empty(IconPath.PEERS, "暂无在线节点", "连接网络后，可在这里查看对端、实际连接地址和延迟。") }
        else {
            item { Search(q, "搜索设备、IP、ID 或协议") { q = it } }
            if (rows.size > 1)
                item {
                    val keys = listOf("") + rows.map { it.id }
                    Picker(
                        keys.map { vm.settings.find(it)?.name ?: "全部网络" },
                        keys.indexOf(selected),
                    ) {
                        select(keys[it])
                    }
                }
            if (q.isNotBlank() && groups.values.all { it.isEmpty() })
                item { Empty(IconPath.SEARCH, "未找到匹配节点", "请尝试其他名称、地址或协议。") }
            groups.forEach { (row, list) ->
                if (q.isBlank() || list.isNotEmpty()) {
                    item(key = row.id) {
                        Section(vm.settings.find(row.id)?.name ?: "网络") {
                            Tag("${list.size} / ${row.count}")
                        }
                    }
                    if (row.count == 0) item { Panel { Detail("正在等待节点加入，请确认初始节点、网络名称和密钥。") } }
                    items(list, key = { row.id + ":" + it.id }) { peer -> PeerPanel(peer, devices) }
                    if (row.count > row.peers.size) item { Detail("当前显示前 ${row.peers.size} 个节点") }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun interfaces(context: Context): Map<String, String> = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    cm.allNetworks
        .filter {
            cm.getNetworkCapabilities(it)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
        }
        .mapNotNull(cm::getLinkProperties)
        .flatMap { props ->
            val name = props.interfaceName ?: return@flatMap emptyList()
            props.linkAddresses.mapNotNull { l ->
                l.address.hostAddress?.substringBefore('%')?.let { it to name }
            }
        }
        .groupBy({ it.first }, { it.second })
        .mapNotNull { (ip, names) -> names.distinct().singleOrNull()?.let { ip to it } }
        .toMap()
}
    .getOrDefault(emptyMap())

@Composable
private fun PeerPanel(p: Peer, interfaces: Map<String, String>) {
    var more by rememberSaveable { mutableStateOf(false) }
    Panel {
        Row(
            Modifier.fillMaxWidth().clickable { more = !more },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Title(p.host)
                if (p.address.isBlank()) Detail("未公布虚拟 IP") else CopyText(p.address)
            }
            Tag(
                if (p.direct) "直连" else "中继 · ${p.hops} 跳",
                if (p.direct) positive else color.primary,
            )
            Glyph(if (more) IconPath.DOWN else IconPath.ARROW, 18.dp, muted)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(
                    "延迟" to metric(p.latency, " ms"),
                    "丢包" to metric(p.loss, "%"),
                    "接收" to if (p.links.isEmpty()) "—" else bytes(p.rx),
                    "发送" to if (p.links.isEmpty()) "—" else bytes(p.tx),
                )
                .forEach { (k, v) ->
                    Column {
                        Detail(k)
                        Title(v, size = 14.sp)
                    }
                }
        }
        if (p.links.isNotEmpty()) {
            HorizontalDivider(color = color.outlineVariant)
            p.links.take(if (more) p.links.size else 1).forEach { link ->
                val local =
                    link.local
                        .substringBeforeLast(':')
                        .removeSurrounding("[", "]")
                        .substringBefore('%')
                val dev = interfaces[local]
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Detail(link.protocol.uppercase(), tint = color.primary)
                    if (link.remote.isNotBlank()) CopyText(link.remote, Modifier.weight(1f), muted)
                    if (dev != null) Tag(dev, positive)
                }
                if (more && link.local.isNotEmpty())
                    Detail("本地 ${link.local}" + if (link.preferred) " · 首选连接" else "")
            }
            if (!more && p.links.size > 1)
                Detail(
                    "另有 ${p.links.size-1} 条连接",
                    Modifier.clickable { more = true },
                    color.primary,
                )
        }
        if (more) {
            HorizontalDivider(color = color.outlineVariant)
            Detail("Peer ID   ${p.id}")
            if (!p.direct) Detail("下一跳   ${p.nextHop}")
            if (p.ip.isNotBlank() && p.ipv6.isNotBlank()) CopyText(p.ipv6)
            if (p.nat.isNotBlank()) Detail("NAT   ${p.nat}")
            if (p.version.isNotBlank()) Detail("EasyTier   ${p.version}")
            if (p.subnets.isNotEmpty()) Detail("共享子网   ${p.subnets.joinToString(" · ")}")
        }
    }
}

@Composable
fun Logs(vm: AppModel) {
    var q by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableIntStateOf(0) }
    val all = vm.snapshot.events
    val time = remember { SimpleDateFormat("HH:mm:ss", Locale.ROOT) }
    val items = all.filter {
        (level == 0 || it.level == "error" || level == 1 && it.level == "warn") &&
            listOf(it.text, vm.settings.find(it.id)?.name.orEmpty(), it.level).any { s ->
                s.contains(q.trim(), true)
            }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = listPadding,
        verticalArrangement = listSpacing,
    ) {
        item { Search(q, "搜索事件或网络") { q = it } }
        item { Picker(listOf("全部", "警告和错误", "错误"), level) { level = it } }
        if (items.isEmpty())
            item {
                Empty(
                    IconPath.LOG,
                    if (all.isEmpty()) "还没有运行日志" else "没有匹配的事件",
                    "只在内存中保留最近 160 条事件。",
                )
            }
        else {
            items(items) { event ->
                val tint =
                    when (event.level) {
                        "error" -> color.error
                        "warn" -> Color(0xffc8802a)
                        else -> color.primary
                    }
                Panel {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Tag(event.level.uppercase(), tint)
                        Title(vm.settings.find(event.id)?.name ?: "系统", Modifier.weight(1f), 14.sp)
                        Detail(time.format(Date(event.time)))
                    }
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(event.text, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
