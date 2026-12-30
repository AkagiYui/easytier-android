package io.github.akagiyui.easytier.ui

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.R
import io.github.akagiyui.easytier.diagnostics.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import kotlinx.coroutines.*

@Composable
internal fun QuickEntry(vm: AppModel) {
    val context = LocalContext.current
    val manager = remember { AppWidgetManager.getInstance(context) }
    val tile = Build.VERSION.SDK_INT >= 33
    val widget = manager.isRequestPinAppWidgetSupported
    if (tile || widget) {
        Detail("磁贴和小组件可以连接已标记自动连接的网络，或断开所有连接。")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (Build.VERSION.SDK_INT >= 33)
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context
                                .getSystemService(StatusBarManager::class.java)
                                .requestAddTileService(
                                    ComponentName(context, NetworkTile::class.java),
                                    "EasyTier",
                                    Icon.createWithResource(context, R.drawable.ic_status),
                                    context.mainExecutor,
                                ) { result ->
                                    vm.notice(
                                        when (result) {
                                            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                                                "已添加磁贴"
                                            StatusBarManager
                                                .TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                                                "磁贴已添加"
                                            else -> "可在快捷设置中手动添加"
                                        },
                                    )
                                }
                        }
                            .onFailure { vm.notice("请在快捷设置中手动添加") }
                    },
                    shape = smallCorners,
                ) {
                    Text("添加磁贴")
                }
            if (widget)
                OutlinedButton(
                    onClick = {
                        val accepted = runCatching {
                            manager.requestPinAppWidget(
                                ComponentName(context, NetworkWidget::class.java),
                                null,
                                null,
                            )
                        }
                            .getOrDefault(false)
                        if (!accepted) vm.notice("请在桌面小组件列表中添加")
                    },
                    shape = smallCorners,
                ) {
                    Text("桌面小组件")
                }
        }
    } else Detail("可从快捷设置中添加 EasyTier 磁贴。")
}

@Composable
internal fun SettingsTools() {
    var diagnostics by rememberSaveable { mutableStateOf(false) }
    var module by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    Panel {
        Title("工具")
        RowSetting("网络诊断", "连接状态、移动流量和路由策略", IconPath.PULSE) { diagnostics = true }
        HorizontalDivider(color = color.outlineVariant)
        RowSetting("管理 Magisk 模块", "可选 · 通过 su 控制已安装的模块", IconPath.NET) { ask = true }
    }
    if (ask)
        Confirmation(
            "访问模块管理器？",
            "将使用 su 读取 EasyTier Magisk Module 的网络列表。模块配置与本应用相互独立，关闭应用不会断开模块网络。",
            "读取列表",
            { ask = false },
        ) {
            ask = false
            module = true
        }
    if (diagnostics) DiagnosticsDialog { diagnostics = false }
    if (module) ModuleDialog { module = false }
}

@Composable
private fun DiagnosticsDialog(close: () -> Unit) {
    val context = LocalContext.current
    var report by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var shizuku by remember { mutableStateOf("") }
    var grant by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) {
        report =
            withContext(Dispatchers.IO) {
                runCatching { localReport(context) }.getOrDefault(listOf("网络状态" to "暂时无法读取"))
            }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("网络诊断") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (report == null) LinearProgressIndicator()
                report?.forEach { (name, value) ->
                    Column {
                        Detail(name)
                        Title(value, size = 15.sp)
                    }
                }
                Detail("流量由 Android 按应用 UID 统计，可能存在延迟，不含外部代理应用的流量。")
                HorizontalDivider(color = color.outlineVariant)
                Title("增强诊断", size = 16.sp)
                Detail("可选用 Shizuku 统计 IPv4 和 IPv6 策略条数，检查 Root 网卡使用的规则优先级。")
                if (shizuku.isNotBlank()) Detail(shizuku, tint = color.primary)
                if (working) LinearProgressIndicator()
                else OutlinedButton({ grant = true }, shape = smallCorners) { Text("用 Shizuku 检查") }
            }
        },
        confirmButton = { TextButton(close) { Text("完成") } },
        dismissButton = { TextButton({ revision++ }) { Text("刷新") } },
    )
    if (grant)
        Confirmation("允许增强诊断？", "此操作只读取系统路由策略的数量。需要运行中的 Shizuku 和一次授权。", "继续", { grant = false }) {
            grant = false
            scope.launch {
                working = true
                try {
                    shizuku = EnhancedDiagnostics.run(context)
                } catch (e: Exception) {
                    shizuku = if (e is OperationFailed) reason(e) else "无法读取路由策略，请检查 Shizuku 权限"
                } finally {
                    working = false
                }
            }
        }
}

@Composable
private fun ModuleDialog(close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<ModuleNetwork>?>(null) }
    var issue by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<ModuleNetwork, ModuleAction>?>(null) }
    fun load(action: ModuleAction = ModuleAction.LIST, id: String = "") {
        if (working) return
        working = true
        issue = ""
        scope.launch {
            try {
                list = runInterruptible(Dispatchers.IO) { ModuleApi.run(action, id) }
            } catch (e: Exception) {
                issue = if (e is OperationFailed) reason(e) else "模块不可用，请检查 su 权限、模块版本和启用状态"
            } finally {
                working = false
            }
        }
    }
    LaunchedEffect(Unit) { load() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("EasyTier Magisk Module") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Detail("这里只控制已在模块 WebUI 中保存的网络。请避免和本应用重复连接同一网段。")
                if (working) LinearProgressIndicator()
                if (issue.isNotBlank()) Detail(issue, tint = color.error)
                val rows = list
                if (rows != null && rows.isEmpty()) Detail("模块尚未创建网络")
                LazyColumn(Modifier.heightIn(max = 350.dp), verticalArrangement = listSpacing) {
                    items(rows.orEmpty(), key = { it.id }) { p ->
                        Column {
                            Title(p.name, size = 16.sp)
                            Detail(
                                when {
                                    p.online -> "运行中 · ${p.peerCount} 个节点"
                                    p.desired -> "等待连接"
                                    else -> "未连接"
                                },
                            )
                            Row {
                                val action =
                                    if (p.desired || p.online) ModuleAction.STOP
                                    else ModuleAction.START
                                TextButton({ pending = p to action }, enabled = !working) {
                                    Text(action.verb)
                                }
                                if (p.online)
                                    TextButton(
                                        { pending = p to ModuleAction.RESTART },
                                        enabled = !working,
                                    ) {
                                        Text(if (p.pending) "应用并重连" else "重连")
                                    }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("完成") } },
        dismissButton = { TextButton({ load() }, enabled = !working) { Text("刷新") } },
    )
    pending?.let { (p, action) ->
        Confirmation(
            "${action.verb}模块网络？",
            "将对模块内的「${p.name}」执行操作，可能影响正在使用的连接。",
            action.verb,
            { pending = null },
            action != ModuleAction.START,
        ) {
            pending = null
            load(action, p.id)
        }
    }
}

@Composable
internal fun Licenses(close: () -> Unit) {
    val context = LocalContext.current
    val files = remember { context.assets.list("licenses")?.sorted().orEmpty() }
    var chosen by rememberSaveable { mutableStateOf("") }
    val text by
        produceState("", chosen) {
            value =
                if (chosen.isEmpty()) ""
                else
                    withContext(Dispatchers.IO) {
                        context.assets.open("licenses/$chosen").bufferedReader().use {
                            it.readText()
                        }
                    }
        }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(chosen.ifBlank { "开源许可" }) },
        text = {
            if (chosen.isBlank())
                LazyColumn {
                    item {
                        Detail("EasyTier 与本客户端使用 LGPL-3.0。AndroidX、Kotlin 和 ZXing 使用 Apache-2.0。")
                    }
                    items(files) { name -> TextButton({ chosen = name }) { Text(name) } }
                }
            else
                key(chosen) {
                    Text(
                        text,
                        Modifier.verticalScroll(rememberScrollState()),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
        },
        confirmButton = { TextButton(close) { Text("完成") } },
        dismissButton = { if (chosen.isNotBlank()) TextButton({ chosen = "" }) { Text("返回列表") } },
    )
}
