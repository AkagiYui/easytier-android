package io.github.akagiyui.easytier.engine

import android.content.Context
import android.content.pm.PackageManager
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import io.github.akagiyui.easytier.model.*
import java.io.Closeable
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.json.JSONObject

internal data class Plan(
    val ids: List<String>,
    val addresses: List<String>,
    val routes: List<String>,
    val dns: String?,
    val mtu: Int,
    val exit: Boolean = false,
) {
    companion object {
        fun from(tun: JSONObject, networks: Collection<Network>, mode: Mode): Plan? {
            if (mode == Mode.PROXY) return null
            val addresses = tun.array("addresses").strings()
            if (addresses.isEmpty()) return null
            val ids = tun.array("instance_ids").strings()
            if (ids.isEmpty()) return null
            val active = networks.filter { it.id in ids }
            val exit = active.any { it.config.array("exit_nodes").length() > 0 }
            // A remote subnet announcement may never promote itself to a default route.
            val routes =
                tun.array("routes").strings().filterNot { it.endsWith("/0") }.toMutableSet()
            if (exit) {
                if (mode == Mode.ROOT) throw OperationFailed("Root 模式不接管默认路由，请使用系统 VPN 连接出口节点")
                routes += "0.0.0.0/0"
            }
            if (routes.isEmpty()) throw OperationFailed("网络未提供有效路由")
            val mtu = active.minOfOrNull { it.config.obj("flags").optInt("mtu", 1380) } ?: 1380
            return Plan(
                ids.sorted(),
                addresses.sorted(),
                routes.sorted(),
                tun.str("dns").ifBlank { null },
                mtu,
                exit,
            )
        }
    }
}

internal class InterfaceLease(
    val descriptor: ParcelFileDescriptor,
    private val socket: LocalSocket? = null,
    private val helper: java.lang.Process? = null,
) : Closeable {
    fun alive() = helper?.isAlive != false

    override fun close() {
        runCatching { descriptor.close() }
        runCatching { socket?.close() }
        if (helper != null && !helper.waitFor(3, TimeUnit.SECONDS)) helper.destroy()
    }
}

internal fun VpnGateway.openVpn(
    plan: Plan,
    settings: Settings,
    intent: android.app.PendingIntent,
): InterfaceLease {
    if (VpnService.prepare(this) != null) throw OperationFailed("系统 VPN 未授权，回到应用点击连接")
    val b =
        Builder()
            .setSession("EasyTier")
            .setMtu(plan.mtu)
            .setBlocking(false)
            .setConfigureIntent(intent)
    val external = settings.mode == Mode.EXTERNAL
    if (!external && !plan.exit)
        b.allowFamily(OsConstants.AF_INET).allowFamily(OsConstants.AF_INET6)
    if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
    plan.addresses.forEach {
        b.addAddress(InetAddress.getByName(it.substringBefore('/')), it.substringAfter('/').toInt())
    }
    plan.routes.forEach {
        b.addRoute(InetAddress.getByName(it.substringBefore('/')), it.substringAfter('/').toInt())
    }
    if (external) {
        require(plan.mtu >= 1280) { "外部代理模式的 MTU 至少需要 1280" }
        if (plan.addresses.none { ':' in it }) b.addAddress("fdfe:2:1::1", 128)
        b.addRoute("0.0.0.0", 0)
        b.addRoute("::", 0)
        b.addDnsServer(plan.dns ?: settings.uplink.dns)
        val pkg = settings.uplink.app
        require(pkg != packageName) { "请指定其他代理应用" }
        try {
            if (settings.appRule != AppRule.INCLUDE) b.addDisallowedApplication(pkg)
            else require(pkg !in settings.apps) { "请从允许列表移除外部代理应用以避免回环" }
        } catch (_: PackageManager.NameNotFoundException) {
            throw OperationFailed("未找到所选的外部代理应用")
        }
    } else {
        if (plan.exit) b.addRoute("::", 0)
        plan.dns?.let { b.addDnsServer(it) }
    }
    var applied = 0
    settings.apps.forEach { pkg ->
        if (external && settings.uplink.app == pkg) return@forEach
        try {
            when (settings.appRule) {
                AppRule.ALL -> return@forEach
                AppRule.INCLUDE -> b.addAllowedApplication(pkg)
                AppRule.EXCLUDE -> b.addDisallowedApplication(pkg)
            }
            applied++
        } catch (_: PackageManager.NameNotFoundException) {
            // Uninstalled apps must never turn an empty allow-list into "all".
        }
    }
    if (settings.appRule == AppRule.INCLUDE && applied == 0)
        throw OperationFailed("没有匹配到允许的应用，请检查分应用设置")
    return InterfaceLease(b.establish() ?: throw OperationFailed("系统未能建立 VPN"))
}

internal fun Context.openRoot(plan: Plan): InterfaceLease {
    val helper = applicationInfo.nativeLibraryDir + "/libettun.so"
    if (!helper.matches(Regex("[a-zA-Z0-9_/+.~=-]+"))) throw OperationFailed("应用安装目录无效")
    val token = "et" + UUID.randomUUID().toString().replace("-", "")
    // No user, imported or network supplied data enters this command.
    val server = LocalServerSocket(token)
    var channel: LocalSocket? = null
    var process: java.lang.Process? = null
    try {
        val p = ProcessBuilder("su", "-c", "exec '$helper'").redirectErrorStream(true).start()
        process = p
        p.outputStream.bufferedWriter().use { input ->
            input.appendLine(
                "$token ${Process.myUid()} ${plan.mtu} ${plan.addresses.size} ${plan.routes.size}",
            )
            (plan.addresses + plan.routes).forEach(input::appendLine)
        }
        val poll =
            StructPollfd().apply {
                fd = server.fileDescriptor
                events = OsConstants.POLLIN.toShort()
            }
        val deadline = SystemClock.elapsedRealtime() + 35000L
        while (Os.poll(arrayOf(poll), 250) <= 0) {
            if (!p.isAlive) throw OperationFailed("su 未获授权或设备不支持 Root 网卡")
            if (SystemClock.elapsedRealtime() > deadline) throw OperationFailed("等待 Root 授权超时")
        }
        val socket = server.accept()
        channel = socket
        check(socket.peerCredentials.uid == 0)
        socket.soTimeout = 20000
        if (socket.inputStream.read() != 'T'.code) throw OperationFailed("Root 无法创建 TUN，请检查设备权限和路由")
        val fd =
            socket.ancillaryFileDescriptors?.singleOrNull()
                ?: throw OperationFailed("未收到 Root 网卡描述符")
        val dup =
            try {
                ParcelFileDescriptor.dup(fd)
            } finally {
                Os.close(fd)
            }
        return InterfaceLease(dup, socket, p)
    } catch (e: Exception) {
        runCatching { channel?.close() }
        process?.destroy()
        throw if (e is OperationFailed) e else OperationFailed("无法启动 su 网卡助手，请检查 Root 权限")
    } finally {
        server.close()
    }
}
