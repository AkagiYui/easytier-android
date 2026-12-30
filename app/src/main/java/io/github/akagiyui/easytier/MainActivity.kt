package io.github.akagiyui.easytier

import android.app.Activity
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.engine.Protocol
import io.github.akagiyui.easytier.model.*
import io.github.akagiyui.easytier.ui.*
import kotlinx.coroutines.flow.receiveAsFlow

class MainActivity : ComponentActivity() {
    private val model by viewModels<AppModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MeshTheme(model.settings.theme) {
                val dark = color.background.luminance() < .4f
                LaunchedEffect(dark) {
                    val style = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                }
                App(model)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.bind()
    }

    override fun onStop() {
        model.unbind()
        super.onStop()
    }
}

private enum class Page(val title: String, val label: String, val glyph: IconPath) {
    OVERVIEW("EasyTier", "概览", IconPath.HOME),
    NETWORKS("我的网络", "网络", IconPath.NET),
    NODES("在线节点", "节点", IconPath.PEERS),
    LOGS("运行日志", "日志", IconPath.LOG),
    SETTINGS("设置", "设置", IconPath.GEAR),
}

@Composable
private fun MainActivity.App(vm: AppModel) {
    val snack = remember { SnackbarHostState() }
    var page by rememberSaveable { mutableStateOf(Page.OVERVIEW) }
    var qr by rememberSaveable { mutableStateOf(false) }
    if (qr) ImportQr(vm) { qr = false }
    var peerFocus by rememberSaveable { mutableStateOf("") }
    val vpn =
        rememberLauncherForActivityResult(StartActivityForResult()) { result ->
            val command = vm.pendingAction
            vm.pendingAction = null
            if (
                command != null &&
                    result.resultCode == Activity.RESULT_OK &&
                    VpnService.prepare(this) == null
            ) {
                vm.send(command.first, command.second)
            } else vm.notice("未获得系统 VPN 授权，网络未启动")
        }
    val open =
        rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let { vm.import(it) } }
    val save =
        rememberLauncherForActivityResult(CreateDocument("application/octet-stream"), vm::write)
    val connect: (String, String) -> Unit = { action, id ->
        runCatching {
            val permission = if (vm.settings.mode.vpn) VpnService.prepare(this) else null
            if (permission != null) {
                vm.pendingAction = action to id
                vpn.launch(permission)
            } else vm.send(action, id)
        }
            .onFailure { vm.notice("系统不允许启动 VPN，请检查系统设置") }
    }
    val add = { vm.editing = Network.fresh("Android", vm.settings.networks) }
    val import = { open.launch(arrayOf("*/*")) }
    LaunchedEffect(vm) {
        vm.messages.receiveAsFlow().collect { message -> snack.showSnackbar(message) }
    }
    LaunchedEffect(vm.exporting) {
        val file = vm.exporting ?: return@LaunchedEffect
        if (vm.filePickerOpen) return@LaunchedEffect
        vm.filePickerOpen = true
        runCatching { save.launch(file.name) }
            .onFailure {
                vm.write(null)
                vm.notice("无法打开系统文件选择器")
            }
    }
    LaunchedEffect(vm.loaded, vm.connected) {
        if (vm.loaded && vm.connected && vm.initial) {
            vm.initial = false
            if (vm.settings.networks.any { it.auto && it.id !in vm.snapshot.rows }) {
                if (!vm.settings.mode.vpn || VpnService.prepare(this@App) == null)
                    vm.send(Protocol.AUTO)
                else vm.notice("首次使用请点击连接并允许系统 VPN")
            }
        }
    }

    BackHandler(vm.editing == null && page != Page.OVERVIEW) { page = Page.OVERVIEW }
    Surface(Modifier.fillMaxSize(), color = color.background) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val rail = maxWidth >= 680.dp
            when {
                vm.storeError ->
                    Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Empty(IconPath.SHIELD, "无法读取配置", "解锁手机后重试。原文件已保留。")
                        Action("重试", IconPath.SYNC) { vm.load() }
                    }
                !vm.loaded -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                vm.editing != null ->
                    vm.editing?.let { initial ->
                        key(initial.id) { Editor(vm, initial) { page = Page.NETWORKS } }
                    }
                else ->
                    Row {
                        val navigate: (Page) -> Unit = {
                            page = it
                            peerFocus = ""
                        }
                        if (rail)
                            NavigationRail(
                                windowInsets = WindowInsets(0),
                                containerColor = color.surface,
                            ) {
                                Spacer(Modifier.height(18.dp))
                                Page.entries.forEach { item ->
                                    NavigationRailItem(
                                        item == page,
                                        { navigate(item) },
                                        { Glyph(item.glyph) },
                                        label = { Text(item.label) },
                                    )
                                }
                            }
                        Column(
                            Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Column(Modifier.weight(1f).widthIn(max = 820.dp).fillMaxWidth()) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .heightIn(min = 66.dp)
                                        .padding(start = 20.dp, end = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (page == Page.OVERVIEW) {
                                        Glyph(IconPath.LOGO, 30.dp, color.primary)
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    Title(page.title, Modifier.weight(1f), 24.sp)
                                    when (page) {
                                        Page.NETWORKS -> {
                                            Symbol(IconPath.QR, "扫码导入") { qr = true }
                                            TextButton(onClick = import) {
                                                Glyph(IconPath.IMPORT, 18.dp)
                                                Text(" 导入")
                                            }
                                            Symbol(IconPath.PLUS, "新建网络", action = add)
                                        }
                                        Page.SETTINGS -> Tag("v" + BuildConfig.VERSION_NAME)
                                        Page.LOGS ->
                                            Symbol(
                                                IconPath.BIN,
                                                "清空日志",
                                                vm.snapshot.events.isNotEmpty(),
                                            ) {
                                                vm.signal(Protocol.CLEAR_LOGS)
                                            }
                                        else -> {
                                            if (page == Page.OVERVIEW) Tag(vm.settings.mode.title)
                                            Symbol(IconPath.SYNC, "刷新") {
                                                vm.signal(Protocol.REFRESH)
                                            }
                                        }
                                    }
                                }
                                when (page) {
                                    Page.OVERVIEW ->
                                        Overview(
                                            vm,
                                            connect,
                                            add,
                                            import,
                                            { page = Page.NETWORKS },
                                            { id ->
                                                peerFocus = id
                                                page = Page.NODES
                                            },
                                        )
                                    Page.NETWORKS -> Networks(vm, connect, add, import)
                                    Page.NODES -> Peers(vm, peerFocus) { peerFocus = it }
                                    Page.LOGS -> Logs(vm)
                                    Page.SETTINGS -> Preferences(vm)
                                }
                            }
                            if (!rail)
                                NavigationBar(
                                    containerColor = color.surface,
                                    windowInsets = WindowInsets(0),
                                ) {
                                    Page.entries.forEach { item ->
                                        NavigationBarItem(
                                            item == page,
                                            { navigate(item) },
                                            icon = { Glyph(item.glyph, 23.dp) },
                                            label = { Text(item.label, maxLines = 1) },
                                            colors =
                                                NavigationBarItemDefaults.colors(
                                                    selectedIconColor = color.primary,
                                                    selectedTextColor = color.primary,
                                                    unselectedIconColor = muted,
                                                    unselectedTextColor = muted,
                                                ),
                                        )
                                    }
                                }
                        }
                    }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp))
        }
    }
}
