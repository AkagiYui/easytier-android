package io.github.akagiyui.easytier.ui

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
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*

val listPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp)
val listSpacing = Arrangement.spacedBy(12.dp)

@Composable
fun NewNetwork(add: () -> Unit, import: () -> Unit) {
    Panel {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(62.dp).clip(corners).background(color.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(IconPath.NET, 32.dp, color.primary)
            }
            Title("加入第一个网络", size = 19.sp)
            Detail("在不同设备上使用相同的网络名称和密钥，填写初始节点，或从已有 TOML 文件导入。")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Action("新建网络", IconPath.PLUS, click = add)
                OutlinedButton(onClick = import, shape = smallCorners) { Text("导入 TOML") }
            }
        }
    }
}

@Composable
fun Networks(vm: AppModel, connect: (String, String) -> Unit, add: () -> Unit, import: () -> Unit) {
    val s = vm.settings
    var remove by remember { mutableStateOf<Network?>(null) }
    var export by remember { mutableStateOf<Network?>(null) }
    var qr by remember { mutableStateOf<Network?>(null) }
    var confirmQr by remember { mutableStateOf<Network?>(null) }
    var proxy by remember { mutableStateOf<Network?>(null) }
    var stopAll by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = listPadding,
        verticalArrangement = listSpacing,
    ) {
        if (s.networks.isEmpty()) item { NewNetwork(add, import) }
        else
            item {
                Section("${s.networks.size} 个网络") {
                    if (vm.snapshot.rows.size > 1)
                        TextButton(onClick = { stopAll = true }) {
                            Text("全部断开", color = color.error)
                        }
                    else Tag(s.mode.title)
                }
            }
        items(s.networks, key = { it.id }) { n ->
            val row = vm.snapshot.rows[n.id]
            val active = row != null
            val pending = active && row!!.revision != n.revision
            val c = remember(n.json) { n.config }
            var menu by remember { mutableStateOf(false) }
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title(n.name)
                        val subtitle =
                            listOf(n.networkName.takeIf { it != n.name }, c.str("hostname"))
                                .filterNotNull()
                        Detail(subtitle.joinToString(" · "))
                    }
                    Tag(row?.state ?: "未连接", if (row?.ready == true) positive else muted)
                    Box {
                        Symbol(IconPath.MORE, "更多操作") { menu = true }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(if (n.auto) "取消自动连接" else "启动时自动连接") },
                                onClick = {
                                    menu = false
                                    vm.change { it.save(n.copy(auto = !n.auto)) }
                                },
                            )
                            if (active && !pending)
                                DropdownMenuItem(
                                    text = { Text("重新连接") },
                                    onClick = {
                                        menu = false
                                        connect(Protocol.RESTART, n.id)
                                    },
                                )
                            DropdownMenuItem(
                                text = { Text("导出 TOML") },
                                leadingIcon = { Glyph(IconPath.EXPORT, 18.dp) },
                                onClick = {
                                    menu = false
                                    export = n
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("显示二维码") },
                                leadingIcon = { Glyph(IconPath.QR, 18.dp) },
                                onClick = {
                                    menu = false
                                    confirmQr = n
                                },
                            )
                            if (n.effectivePort(s.mode) != null)
                                DropdownMenuItem(
                                    text = { Text("代理集成") },
                                    onClick = {
                                        menu = false
                                        proxy = n
                                    },
                                )
                            DropdownMenuItem(
                                text = { Text("删除网络", color = if (active) muted else color.error) },
                                enabled = !active,
                                leadingIcon = { Glyph(IconPath.BIN, 18.dp) },
                                onClick = {
                                    menu = false
                                    remove = n
                                },
                            )
                        }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Tag(n.policy.title, muted)
                    if (n.auto) Tag("自动连接")
                    if (n.wifi) Tag("仅 Wi-Fi", muted)
                    if (pending) Tag("配置待生效", color.error)
                    n.effectivePort(s.mode)?.let { Tag("SOCKS5 · $it", muted) }
                    c.array("proxy_network")
                        .length()
                        .takeIf { it > 0 }
                        ?.let { Tag("共享 $it 个子网", muted) }
                }
                vm.snapshot.errors[n.id]?.let { Detail(it, tint = color.error) }
                if (row?.ready == true && row.ip.isNotBlank()) CopyText(row.ip)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (active)
                        OutlinedButton(
                            { vm.send(Protocol.STOP, n.id) },
                            enabled = vm.connected,
                            shape = smallCorners,
                            colors =
                                ButtonDefaults.outlinedButtonColors(contentColor = color.error),
                        ) {
                            Glyph(IconPath.POWER, 17.dp)
                            Text(" 断开")
                        }
                    else
                        Action("连接", IconPath.POWER, vm.connected) { connect(Protocol.START, n.id) }
                    if (pending)
                        Action("应用并重连", IconPath.SYNC, vm.connected) {
                            connect(Protocol.RESTART, n.id)
                        }
                    TextButton(onClick = { vm.editing = n }) {
                        Glyph(IconPath.EDIT, 17.dp)
                        Text(" 编辑")
                    }
                }
            }
        }
    }
    if (stopAll)
        Confirmation("断开所有网络？", "所有连接将中断，已保存的配置会保留。", "全部断开", { stopAll = false }, true) {
            stopAll = false
            vm.send(Protocol.END)
        }
    remove?.let { n ->
        Confirmation("删除「${n.name}」？", "网络配置和密钥将从本机移除。", "删除", { remove = null }, true) {
            vm.remove(n)
            remove = null
        }
    }
    export?.let { n ->
        Confirmation("导出明文配置？", "TOML 包含网络密钥和其他凭据。请保存在可信位置，勿公开分享。", "选择位置", { export = null }) {
            export = null
            vm.prepareExport(n)
        }
    }
    confirmQr?.let { n ->
        Confirmation(
            "显示含密钥的二维码？",
            "扫码者可以获取此网络的完整 TOML 配置及凭据。请确保只有可信设备在场。",
            "显示",
            { confirmQr = null },
        ) {
            confirmQr = null
            qr = n
        }
    }
    qr?.let { n -> ShareQr(n) { qr = null } }
    proxy?.let { n ->
        val row = vm.snapshot.rows[n.id]?.takeIf { it.revision == n.revision }
        val context = LocalContext.current
        var format by remember { mutableIntStateOf(0) }
        var reveal by remember { mutableStateOf(false) }
        val learned = row?.peers.orEmpty().flatMap { it.subnets }
        val text =
            remember(n, row?.ip, learned, format) {
                when (format) {
                    0 -> n.mihomo(row?.ip.orEmpty(), learned)
                    1 -> n.singBox(row?.ip.orEmpty(), learned)
                    else -> n.socksUri()
                }
            }
        val suffix = listOf("yaml", "json", "txt")[format]
        AlertDialog(
            onDismissRequest = { proxy = null },
            properties =
                androidx.compose.ui.window.DialogProperties(
                    securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn,
                ),
            title = { Text("接入其他代理") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Detail("使用本地 SOCKS5 模式与其他 VPN 共存。在另一个 VPN 中排除 EasyTier，并确保虚拟网段不会被跳过。")
                    Picker(listOf("Mihomo", "sing-box", "SOCKS5"), format) { format = it }
                    val ranges = n.ranges(row?.ip.orEmpty(), learned)
                    if (ranges.isNotEmpty()) Detail("转入组网的 IPv4 网段\n" + ranges.joinToString("\n"))
                    else Detail("尚未分配地址，请先连接或自行补充分流规则。", tint = color.error)
                    if (format == 2) Detail("可在 NekoBox 等客户端添加 SOCKS5 节点，按上方网段路由。")
                    else Detail("将代理与规则合并到已有配置。未匹配流量默认直连。")
                    Detail("包含本机代理密码，不含网络密钥。请勿公开。")
                    Toggle("查看明文", reveal) { reveal = it }
                    if (reveal) SelectionText(text)
                }
            },
            confirmButton = {
                TextButton({
                    vm.exporting = Export("easytier-${n.effectivePort(s.mode)}.$suffix", text)
                    proxy = null
                }) {
                    Text("导出")
                }
            },
            dismissButton = {
                TextButton({
                    copy(context, text, true)
                    proxy = null
                }) {
                    Text("复制")
                }
            },
        )
    }
}

@Composable
fun SelectionText(value: String) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(
            value,
            Modifier.fillMaxWidth()
                .clip(smallCorners)
                .background(color.surfaceVariant)
                .padding(12.dp),
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 19.sp,
        )
    }
}
