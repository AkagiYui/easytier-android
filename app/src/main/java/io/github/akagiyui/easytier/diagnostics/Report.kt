package io.github.akagiyui.easytier.diagnostics

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.*
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import io.github.akagiyui.easytier.BuildConfig
import io.github.akagiyui.easytier.engine.OperationFailed
import io.github.akagiyui.easytier.model.bytes
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku

@Suppress("DEPRECATION")
internal fun localReport(context: Context): List<Pair<String, String>> {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    val kinds =
        listOf(
            NetworkCapabilities.TRANSPORT_WIFI to "Wi-Fi",
            NetworkCapabilities.TRANSPORT_CELLULAR to "移动网络",
            NetworkCapabilities.TRANSPORT_ETHERNET to "以太网",
            NetworkCapabilities.TRANSPORT_VPN to "VPN",
        )
    val connection =
        kinds.filter { caps?.hasTransport(it.first) == true }.joinToString(" · ") { it.second }
    val power = context.getSystemService(PowerManager::class.java)
    val mobile = runCatching {
        var rx = 0L
        var tx = 0L
        val now = System.currentTimeMillis()
        context
            .getSystemService(NetworkStatsManager::class.java)
            .queryDetailsForUid(
                ConnectivityManager.TYPE_MOBILE,
                null,
                now - 7 * 86400000L,
                now,
                Process.myUid(),
            )
            .use { stats ->
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    if (!stats.getNextBucket(bucket)) break
                    rx += bucket.rxBytes
                    tx += bucket.txBytes
                }
            }
        "↓ ${bytes(rx)}   ↑ ${bytes(tx)}"
    }
        .getOrDefault("系统未提供")
    return listOf(
        "当前网络" to connection.ifBlank { "无连接" },
        "互联网验证" to
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) "已通过"
            else "未通过",
        "系统省电模式" to if (power.isPowerSaveMode) "开启" else "关闭",
        "后台电池优化" to
            if (power.isIgnoringBatteryOptimizations(context.packageName)) "未限制" else "由系统管理",
        "近 7 天应用移动流量" to mobile,
    )
}

/** One fixed read-only call. Only aggregate counts leave this optional user service. */
class RouteInspector : IRouteInspector.Stub() {
    override fun destroy() {
        Process.killProcess(Process.myPid())
    }

    override fun inspect(): String {
        val summary = mutableListOf<String>()
        for (family in listOf("-4", "-6")) {
            val child = ProcessBuilder("/system/bin/ip", family, "rule", "show").start()
            val rules =
                try {
                    val lines =
                        child.inputStream.bufferedReader().useLines { it.take(8192).toList() }
                    if (!child.waitFor(3, TimeUnit.SECONDS) || child.exitValue() != 0) null
                    else lines
                } finally {
                    if (child.isAlive) child.destroy()
                }
            val title = "IPv" + family.last()
            if (rules == null) summary.add("$title 无法读取策略")
            else {
                val overlay = rules.count { it.startsWith("17862:") }
                summary.add("$title 共 ${rules.size} 条策略，优先级 17862 占 $overlay 条")
            }
        }
        return summary.joinToString("\n")
    }
}

internal object EnhancedDiagnostics {
    private const val REQUEST = 6517

    fun available(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.getVersion() >= 13
    }
        .getOrDefault(false)

    private suspend fun authorize(): Boolean {
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return true
        val result = CompletableDeferred<Boolean>()
        val callback = Shizuku.OnRequestPermissionResultListener { code, granted ->
            if (code == REQUEST) result.complete(granted == PackageManager.PERMISSION_GRANTED)
        }
        Shizuku.addRequestPermissionResultListener(callback)
        try {
            Shizuku.requestPermission(REQUEST)
            return withTimeoutOrNull(60000) { result.await() } == true
        } finally {
            Shizuku.removeRequestPermissionResultListener(callback)
        }
    }

    suspend fun run(context: Context): String {
        if (!available()) throw OperationFailed("需要先启动 Shizuku 13 或更高版本")
        if (!authorize()) throw OperationFailed("未获得 Shizuku 诊断权限")
        val request =
            Shizuku.UserServiceArgs(ComponentName(context, RouteInspector::class.java))
                .daemon(false)
                .processNameSuffix("route_inspector")
                .version(BuildConfig.VERSION_CODE)
        val ready = CompletableDeferred<IBinder>()
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    ready.complete(service)
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    ready.completeExceptionally(OperationFailed("诊断已断开"))
                }
            }
        try {
            Shizuku.bindUserService(request, connection)
            val binder =
                withTimeoutOrNull(8000) { ready.await() } ?: throw OperationFailed("等待诊断接口超时")
            return withContext(Dispatchers.IO) {
                IRouteInspector.Stub.asInterface(binder).inspect()
            }
        } finally {
            runCatching { Shizuku.unbindUserService(request, connection, true) }
        }
    }
}
