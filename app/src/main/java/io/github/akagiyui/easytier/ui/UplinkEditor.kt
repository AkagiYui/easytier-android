package io.github.akagiyui.easytier.ui

import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun UplinkEditor(old: Uplink, dismiss: () -> Unit, save: (Uplink) -> Unit) {
    var config by remember { mutableStateOf(old) }
    var port by remember { mutableStateOf(old.port.toString()) }
    var selecting by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    val context = LocalContext.current
    val apps by
        produceState<List<Pair<String, String>>>(emptyList()) {
            value =
                withContext(Dispatchers.IO) {
                    val pm = context.packageManager
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(
                            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                            PackageManager.MATCH_ALL,
                        )
                        .filter { it.activityInfo.packageName != context.packageName }
                        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                        .distinctBy { it.first }
                        .sortedBy { it.second.lowercase() }
                }
        }
    val valid = runCatching { config.validate() }.exceptionOrNull()
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (selecting) "选择代理应用" else "外部 SOCKS5") },
        text = {
            if (selecting)
                Column {
                    Search(filter, "搜索应用或包名") { filter = it }
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(
                            apps.filter {
                                it.first.contains(filter, true) || it.second.contains(filter, true)
                            },
                            key = { it.first },
                        ) { (id, name) ->
                            RowSetting(name, id) {
                                config = config.copy(app = id)
                                selecting = false
                            }
                        }
                    }
                }
            else
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Detail("请先让代理应用以「仅代理」模式运行，并启用 SOCKS5 UDP。所选应用会绕过 VPN，以免流量回环。")
                    RowSetting("代理应用", config.app.ifBlank { "选择提供本机代理的应用" }, IconPath.PHONE) {
                        selecting = true
                    }
                    Field("127.0.0.1 端口", port, number = true) {
                        if (it.length <= 5) {
                            port = it
                            config = config.copy(port = it.toIntOrNull() ?: 0)
                        }
                    }
                    Field("用户名 · 可选", config.user) { config = config.copy(user = it) }
                    Field("密码 · 可选", config.password, secret = true) {
                        config = config.copy(password = it)
                    }
                    Field("DNS 服务器 · 通过代理", config.dns) { config = config.copy(dns = it.trim()) }
                    Detail("启用 Magic DNS 后优先使用组网 DNS。外部代理不可用时，其他应用的联网可能中断。")
                    if (valid != null && config.app.isNotEmpty())
                        Detail(reason(valid), tint = color.error)
                }
        },
        confirmButton = {
            if (!selecting) TextButton({ save(config) }, enabled = valid == null) { Text("启用") }
        },
        dismissButton = {
            TextButton({ if (selecting) selecting = false else dismiss() }) {
                Text(if (selecting) "返回" else "取消")
            }
        },
    )
}
