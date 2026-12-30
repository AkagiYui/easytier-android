package io.github.akagiyui.easytier.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Preferences(vm: AppModel) {
    val context = LocalContext.current
    val s = vm.settings
    val offline = vm.snapshot.rows.isEmpty() && vm.connected
    var license by rememberSaveable { mutableStateOf(false) }
    if (license) Licenses { license = false }
    var apps by rememberSaveable { mutableStateOf(false) }
    var notifications by remember { mutableStateOf(false) }
    var external by rememberSaveable { mutableStateOf(false) }
    var root by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(RequestPermission()) { allowed ->
            notifications = allowed
            if (!allowed) vm.notice("可在应用通知设置中手动开启")
        }
    LifecycleResumeEffect(Unit) {
        notifications =
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = listPadding,
        verticalArrangement = listSpacing,
    ) {
        item {
            Panel {
                Title("运行模式")
                Mode.entries.forEach { mode ->
                    val description =
                        when (mode) {
                            Mode.VPN -> "使用系统 VPN，多个网络共用一张虚拟网卡。"
                            Mode.ROOT -> "用 su 创建独立网卡，无需安装模块。保留系统 VPN 槽位。"
                            Mode.EXTERNAL -> "由 EasyTier 管理组网，其余 TCP 和 UDP 流量转给本机 SOCKS5。"
                            Mode.PROXY -> "不占用系统 VPN。每个网络提供独立的 TCP 和 UDP 代理。"
                        }
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(smallCorners)
                            .clickable(enabled = offline) {
                                if (mode == Mode.ROOT && s.mode != mode) root = true
                                else if (mode == Mode.EXTERNAL) external = true
                                else vm.change { it.copy(mode = mode) }
                            }
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.mode == mode, onClick = null, enabled = offline)
                        Spacer(Modifier.width(13.dp))
                        Column {
                            Text(mode.title, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                            Detail(description)
                        }
                    }
                }
                if (!offline) Detail("断开所有网络后可以更改模式和分应用设置。", tint = color.primary)
                if (s.mode.vpn) {
                    if (s.mode == Mode.EXTERNAL)
                        RowSetting(
                            "外部代理",
                            s.uplink.app + " · 127.0.0.1:${s.uplink.port}",
                            IconPath.WORLD,
                            offline,
                        ) {
                            external = true
                        }
                    HorizontalDivider(color = color.outlineVariant)
                    RowSetting(
                        "分应用路由",
                        s.appRule.title +
                            if (s.appRule == AppRule.ALL) "" else " · ${s.apps.size} 个应用",
                        IconPath.NET,
                        offline,
                    ) {
                        apps = true
                    }
                } else if (s.mode == Mode.PROXY) {
                    Detail("代理要求密码。可单独开放本机服务，支持导出 Mihomo 和 sing-box 规则。")
                } else {
                    Detail("Root 模式仅添加组网路由，不接管系统 DNS 和默认路由。使用其他 VPN 时，实际分流取决于它的规则。")
                }
            }
        }
        item {
            Panel {
                Title("启动与通知")
                Toggle("开机后自动连接", s.onBoot, "解锁后连接已标记自动连接的网络。部分系统还需允许自启动。") { value ->
                    vm.change { it.copy(onBoot = value) }
                }
                RowSetting(
                    "连接通知",
                    if (notifications) "已允许，可从通知栏断开网络" else "在通知栏显示网络状态和断开按钮",
                    IconPath.PULSE,
                ) {
                    if (Build.VERSION.SDK_INT >= 33 && !notifications)
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else
                        runCatching {
                            context.startActivity(
                                Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(
                                        AndroidSettings.EXTRA_APP_PACKAGE,
                                        context.packageName,
                                    ),
                            )
                        }
                }
                QuickEntry(vm)
            }
        }
        item { SettingsTools() }
        item {
            Panel {
                Title("外观")
                Picker(Theme.entries.map { it.title }, s.theme.ordinal) { index ->
                    vm.change { it.copy(theme = Theme.entries[index]) }
                }
            }
        }
        item {
            Panel {
                Title("关于 EasyTier")
                Detail(
                    "非官方 Android 客户端 · v${BuildConfig.VERSION_NAME}\nEasyTier 核心 v2.7.2 · 包含移动省电调整",
                )
                Detail("配置和凭据通过 Android Keystore 加密保存在本机。首次使用后建议将重要配置导出到安全位置。")
                RowSetting("开源许可", "查看应用与第三方组件的许可", IconPath.INFO) { license = true }
                RowSetting("源代码", "GitHub · LGPL-3.0", IconPath.CODE) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                "https://github.com/AkagiYui/easytier-android".toUri(),
                            ),
                        )
                    }
                        .onFailure { vm.notice("设备未安装浏览器") }
                }
                RowSetting("EasyTier 上游", "查看项目与使用文档", IconPath.WORLD) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                "https://github.com/EasyTier/EasyTier".toUri(),
                            ),
                        )
                    }
                        .onFailure { vm.notice("设备未安装浏览器") }
                }
            }
        }
    }
    if (root)
        Confirmation(
            "使用 Root 网卡？",
            "连接时会请求 su 授权以创建临时网卡和指定网段路由。核心仍以应用身份运行，断开后移除临时网卡。",
            "使用 Root",
            { root = false },
        ) {
            root = false
            vm.change { it.copy(mode = Mode.ROOT) }
        }
    if (external)
        UplinkEditor(s.uplink, { external = false }) { value ->
            external = false
            vm.change { it.copy(mode = Mode.EXTERNAL, uplink = value) }
        }
    if (apps)
        AppSelector(s, { apps = false }) { rule, picked ->
            apps = false
            vm.change {
                it.copy(appRule = rule, apps = if (rule == AppRule.ALL) emptySet() else picked)
            }
        }
}

private data class Installed(val id: String, val label: String)

@Composable
private fun AppSelector(s: Settings, dismiss: () -> Unit, apply: (AppRule, Set<String>) -> Unit) {
    val context = LocalContext.current
    val apps by
        produceState<List<Installed>?>(null) {
            value =
                withContext(Dispatchers.IO) {
                    val pm = context.packageManager
                    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
                        .filter { it.activityInfo.packageName != context.packageName }
                        .map { Installed(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
                        .distinctBy { it.id }
                        .sortedBy { it.label.lowercase() }
                }
        }
    var selected by remember { mutableStateOf(s.apps) }
    var rule by remember { mutableStateOf(s.appRule) }
    var q by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("分应用路由") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Picker(AppRule.entries.map { it.title }, rule.ordinal) {
                    rule = AppRule.entries[it]
                }
                if (rule == AppRule.ALL) Detail("所有应用都可访问虚拟网络，其他流量照常路由。")
                else {
                    Search(q, "筛选应用名称或包名") { q = it }
                    Detail("已选 ${selected.size} 个 · 只列出可启动的应用")
                    if (apps == null) LinearProgressIndicator()
                    LazyColumn(Modifier.heightIn(max = 350.dp)) {
                        items(
                            apps.orEmpty().filter {
                                it.label.contains(q, true) || it.id.contains(q, true)
                            },
                            key = { it.id },
                        ) { app ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        selected =
                                            if (app.id in selected) selected - app.id
                                            else selected + app.id
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(app.id in selected, onCheckedChange = null)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Title(app.label, size = 14.sp)
                                    Detail(app.id)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                { apply(rule, selected) },
                enabled = rule != AppRule.INCLUDE || selected.isNotEmpty(),
            ) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
    )
}
