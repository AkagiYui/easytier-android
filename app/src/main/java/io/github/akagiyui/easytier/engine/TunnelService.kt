package io.github.akagiyui.easytier.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.*
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.*
import androidx.core.content.ContextCompat
import io.github.akagiyui.easytier.MainActivity
import io.github.akagiyui.easytier.R
import io.github.akagiyui.easytier.model.*
import io.github.akagiyui.easytier.model.Network
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

/**
 * One serialized controller in :engine. UI bindings are observers, never owners. Running instances
 * keep their applied configuration until an explicit restart.
 */
class TunnelService : android.app.Service() {
    private val journal by lazy { SessionJournal(this) }
    private var transportChanged = false
    private val powerLevels = mutableMapOf<String, Int>()
    @Volatile private var diagnostics = "inactive"

    // Android shell's dumpsys reports aggregate counters only. Never expose profile or endpoint
    // data.
    override fun dump(
        fd: java.io.FileDescriptor,
        writer: java.io.PrintWriter,
        args: Array<out String>,
    ) {
        writer.println(diagnostics)
    }

    private val worker = HandlerThread("network-control")
    private lateinit var handler: Handler
    private lateinit var messenger: Messenger
    private lateinit var manager: NotificationManager
    private lateinit var cm: ConnectivityManager
    private val clients = mutableSetOf<Messenger>()
    private val desired = linkedMapOf<String, Network>()
    private val launched = mutableMapOf<String, Long>()
    private val paused = mutableMapOf<String, String>()
    private val failures = mutableMapOf<String, String>()
    private val events = ArrayDeque<JSONObject>()
    private var applied: Settings = Settings()
    private var lease: InterfaceLease? = null
    private var plan: Plan? = null
    private var lastStatus = JSONObject()
    private var lastNotify = ""
    private var startup = false
    private var lastPower = 0L
    private var lastPoll = 0L
    private var errorCount = 0
    private var monitorRegistered = false
    private var nativeReady = false
    private var lastStart = 0
    private var sequence = 0L
    private var currentBattery = -1
    @Volatile private var closed = false
    @Volatile private var gateway: GatewayLease? = null
    @Volatile private var vpnMode = false

    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) = onPathChanged()

            override fun onLost(network: android.net.Network) = onPathChanged()

            override fun onCapabilitiesChanged(
                network: android.net.Network,
                nc: NetworkCapabilities,
            ) = wake()
        }
    private val signals =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = wake()
        }

    override fun onCreate() {
        super.onCreate()
        worker.start()
        handler = Handler(worker.looper)
        manager = getSystemService(NotificationManager::class.java)
        cm = getSystemService(ConnectivityManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "网络连接", NotificationManager.IMPORTANCE_LOW),
        )
        messenger =
            Messenger(
                object : Handler(worker.looper) {
                    override fun handleMessage(msg: Message) {
                        if (msg.sendingUid != Process.myUid() || closed) return
                        when (msg.what) {
                            Protocol.SUBSCRIBE -> {
                                clients.add(msg.replyTo ?: return)
                                schedule()
                            }
                            Protocol.UNSUBSCRIBE -> clients.remove(msg.replyTo)
                            Protocol.REFRESH -> schedule()
                            Protocol.CLIENT_CONFIG -> {
                                val args = msg.data
                                val reply = msg.replyTo ?: return
                                val id = args.getString("id") ?: return
                                val conf = runCatching {
                                    check(
                                        id in launched &&
                                            desired[id]?.revision == args.getLong("revision"),
                                    )
                                    Native.request(
                                            "portal",
                                            JSONObject()
                                                .put("id", id)
                                                .put("client", args.getString("name")),
                                        )
                                        .getString("conf")
                                }
                                    .getOrNull()
                                runCatching {
                                    reply.send(
                                        Message.obtain(null, Protocol.CLIENT_CONFIG).apply {
                                            data =
                                                Bundle().apply {
                                                    putString("conf", conf)
                                                    putString("address", args.getString("address"))
                                                }
                                        },
                                    )
                                }
                            }
                            Protocol.CLEAR_LOGS -> {
                                events.clear()
                                publish()
                            }
                            Protocol.SYNC ->
                                guarded {
                                    syncPreferences()
                                    QuickControls.refresh(this@TunnelService, force = true)
                                    schedule()
                                }
                        }
                    }
                },
            )
    }

    override fun onBind(intent: Intent): IBinder? =
        if (intent.action == Protocol.WATCH) messenger.binder else null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = if (intent == null) RESTORE else intent.action ?: Protocol.END
        val id = intent?.getStringExtra("id").orEmpty()
        val note = notification("正在更新网络")
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(NOTICE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTICE, note)
        handler.post {
            lastStart = startId
            lastNotify = ""
            guarded {
                when (action) {
                    Protocol.START,
                    Protocol.RESTART,
                    Protocol.AUTO,
                    RESTORE -> {
                        val settings = Vault(this).read()
                        if (desired.isEmpty()) {
                            if (settings.mode == Mode.EXTERNAL) settings.uplink.validate()
                            applied = settings
                            vpnMode = applied.mode.vpn
                            if (vpnMode && VpnService.prepare(this) != null)
                                throw OperationFailed("请先授予系统 VPN 权限")
                            if (vpnMode && gateway == null) {
                                val handle = GatewayLease(this, ::revoked)
                                gateway = handle
                                handle.connect()
                            }
                            if (!Native.setProtector(if (vpnMode) this else null))
                                throw OperationFailed("底层连接保护初始化失败")
                            nativeReady = true
                            monitor()
                        }
                        if (settings.mode != applied.mode) throw OperationFailed("请断开所有网络后切换运行模式")
                        failures.remove("")
                        val targets =
                            when (action) {
                                RESTORE ->
                                    journal.read()?.restore(settings).orEmpty().also {
                                        if (it.isNotEmpty())
                                            log("", "info", "系统重启了服务，正在恢复 ${it.size} 个网络")
                                    }
                                Protocol.AUTO -> settings.networks.filter { it.auto }
                                else -> listOfNotNull(settings.find(id))
                            }
                        for (p in targets) {
                            failures.remove(p.id)
                            if (
                                applied.mode == Mode.EXTERNAL &&
                                    p.effectivePort(applied.mode) == applied.uplink.port
                            ) {
                                error(p.id, "外部代理和本地代理不能使用相同端口")
                                continue
                            }
                            val conflict =
                                desired.values.firstNotNullOfOrNull {
                                    p.conflicts(it, applied.mode)
                                }
                            if (conflict != null || (p.id !in desired && desired.size >= 12)) {
                                error(p.id, conflict ?: "最多同时运行 12 张网络")
                                continue
                            }
                            if (action == Protocol.RESTART && p.id in desired) {
                                stopInstance(p.id)
                                log(p.id, "info", "正在应用已保存的配置")
                            }
                            if (p.id !in desired || action == Protocol.RESTART) desired[p.id] = p
                        }
                    }
                    Protocol.STOP -> {
                        stopNetwork(id)
                        failures.remove(id)
                    }
                    Protocol.END -> stopEverything()
                }
            }
            checkpoint()
            schedule()
        }
        return if (action == Protocol.END) START_NOT_STICKY else START_STICKY
    }

    // Called synchronously, before the core connects the underlying socket.
    @Suppress("unused")
    fun protectSocket(fd: Int): Boolean =
        !closed &&
            vpnMode &&
            runCatching { gateway?.service?.protect(fd) == true }.getOrDefault(false)

    private fun syncPreferences() {
        if (desired.isEmpty()) return
        val latest = Vault(this).read()
        desired.replaceAll { id, old ->
            latest.find(id)?.let {
                old.copy(
                    policy = it.policy,
                    minBattery = it.minBattery,
                    wifi = it.wifi,
                    idleMinutes = it.idleMinutes,
                    auto = it.auto,
                )
            } ?: old
        }
        lastPower = 0
    }

    private fun monitor() {
        if (monitorRegistered) return
        val request =
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
        cm.registerNetworkCallback(request, callback, handler)
        ContextCompat.registerReceiver(
            this,
            signals,
            IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_BATTERY_LOW)
                addAction(Intent.ACTION_BATTERY_OKAY)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        monitorRegistered = true
    }

    private fun onPathChanged() {
        // Registered on the controller's handler. Re-evaluate immediately without dropping healthy
        // links.
        transportChanged = true
        wake()
    }

    private fun wake() {
        if (!closed)
            handler.post {
                if (desired.isNotEmpty()) {
                    lastPower = 0
                    schedule(300)
                }
            }
    }

    @Suppress("DEPRECATION")
    private fun conditions(): Conditions {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val percent = if (scale > 0 && level >= 0) 100 * level / scale else -1
        val wifi =
            cm.allNetworks.any { n ->
                val caps = cm.getNetworkCapabilities(n)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
        return Conditions(
            getSystemService(PowerManager::class.java).isInteractive,
            (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
            percent,
            wifi,
        )
    }

    private fun checkpoint() {
        if (lastStart == 0) return
        runCatching { journal.update(applied.mode, desired.values) }
            .onFailure { log("", "warn", "无法记录运行状态，进程回收后需手动重连") }
    }

    private val update = Runnable {
        if (closed) return@Runnable
        var ok = true
        try {
            reconcile()
            errorCount = 0
        } catch (e: Exception) {
            ok = false
            val reason = report(e)
            log("", "error", reason)
            if (e is OperationFailed || ++errorCount >= 3) {
                desired.keys.forEach { failures[it] = reason }
                stopEverything()
            }
        }
        checkpoint()
        val ready =
            lastStatus.array("rows").objects().count { row ->
                val id = row.str("id")
                id in launched &&
                    row.str("state") == "Running" &&
                    (applied.mode == Mode.PROXY || plan?.ids?.contains(id) == true)
            }
        val light = powerLevels.values.count { it == 1 }
        val deep = powerLevels.values.count { it == 2 }
        diagnostics =
            "desired=${desired.size} running=$ready light=$light deep=$deep observers=${clients.size}"
        QuickControls.refresh(this, desired.size, ready)
        if (desired.isEmpty()) {
            finishSession()
        } else {
            val text =
                when {
                    !ok -> "正在恢复连接"
                    launched.isEmpty() -> paused.values.firstOrNull() ?: "等待连接条件"
                    startup -> "正在建立连接"
                    deep > 0 && deep == launched.size -> "$deep 个网络运行中 · 深度省电"
                    light + deep > 0 -> "${launched.size} 个网络运行中 · ${light+deep} 个省电中"
                    else -> "${launched.size} 个网络运行中 · ${applied.mode.title}"
                }
            if (lastNotify != text) {
                lastNotify = text
                manager.notify(NOTICE, notification(text))
            }
            schedule(
                when {
                    !ok -> 2000L
                    startup -> 850L
                    clients.isNotEmpty() -> 2500L
                    else -> 30000L
                },
            )
        }
        publish()
    }

    private fun schedule(delay: Long = 0) {
        if (closed) return
        handler.removeCallbacks(update)
        handler.postDelayed(update, delay)
    }

    private fun reconcile() {
        if (desired.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val check = lastPower == 0L || now - lastPower >= 30000
        if (check || desired.keys.any { it !in paused && it !in launched }) {
            val env = conditions()
            currentBattery = env.percent
            for (p in desired.values.toList()) {
                val reason = env.pause(p)
                if (reason != null) {
                    if (p.id in launched) stopInstance(p.id)
                    if (paused.put(p.id, reason) != reason) log(p.id, "info", reason)
                } else if (p.id !in launched) {
                    paused.remove(p.id)
                    try {
                        p.validate(applied.mode)
                        Native.start(p, applied.mode)
                        launched[p.id] = now
                        log(p.id, "info", "正在启动网络")
                    } catch (e: Exception) {
                        fail(p.id, report(e))
                    }
                }
            }
            val eligible = JSONObject()
            if (transportChanged && vpnMode && lease != null) {
                runCatching { gateway?.service?.setUnderlyingNetworks(null) }
            }
            desired.values.forEach { eligible.put(it.id, !transportChanged && env.saving(it)) }
            transportChanged = false
            val power =
                Native.request(
                    "power",
                    JSONObject().put("elapsed", now / 1000).put("eligible", eligible),
                )
            for (p in desired.values.toList()) {
                if (
                    p.policy == Policy.IDLE &&
                        power.obj(p.id).optLong("idle") >= p.idleMinutes * 60L
                ) {
                    log(p.id, "info", "达到空闲时长，已自动断开")
                    stopNetwork(p.id)
                }
            }
            lastPower = now
        }
        val detail = clients.isNotEmpty()
        val status = Native.request("status", JSONObject().put("detail", detail))
        lastPoll = now
        for (e in status.array("events").objects()) {
            log(e.str("id"), e.str("level"), e.str("message"), e.optLong("at"))
        }
        val rows = status.array("rows").objects()
        val tun = status.obj("tun")
        var changed = false
        for (row in rows) {
            val key = row.str("id")
            if (key !in launched) continue
            val level = row.optInt("stage")
            val previous = powerLevels.put(key, level)
            if (previous != null && previous != level) {
                log(
                    key,
                    "info",
                    when (level) {
                        2 -> "进入深度省电，保留可用连接"
                        1 -> "进入轻度省电，降低探测频率"
                        else -> "退出省电，恢复正常连接维护"
                    },
                )
            }
            if (row.optBoolean("failed") || row.str("state") == "Stopped") {
                fail(key, "核心启动失败，请检查地址、网络密钥和监听端口")
                changed = true
            } else if (row.str("state") != "Running" && now - launched.getValue(key) > 45000) {
                fail(key, "等待核心就绪超时")
                changed = true
            }
        }
        for (e in tun.array("rejected").objects()) {
            val key = e.str("instance_id")
            if (key in launched) {
                fail(key, "虚拟地址或共享路由与已连接的网络冲突")
                changed = true
            }
        }
        startup = changed || rows.any { it.str("state") != "Running" }
        if (!changed) {
            val next = Plan.from(tun, desired.values, applied.mode)
            if (next != plan || lease?.alive() == false) {
                install(next)
            }
            if (applied.mode != Mode.PROXY && launched.isNotEmpty() && next == null) startup = true
        }
        lastStatus = status
    }

    private fun install(next: Plan?) {
        val old = lease
        if (next == null) {
            if (old != null) runCatching { Native.attach(0, emptyList()) }
            old?.close()
            plan = null
            lease = null
            return
        }
        if (applied.mode == Mode.ROOT && old != null) {
            Native.attach(0, emptyList())
            old.close()
            lease = null
            plan = null
        }
        val fresh =
            if (applied.mode.vpn) checkNotNull(gateway).service.openVpn(next, applied, openIntent())
            else openRoot(next)
        try {
            val external =
                if (applied.mode == Mode.EXTERNAL)
                    applied.uplink
                        .encode()
                        .put("routes", JSONArray(next.routes))
                        .put("mtu", next.mtu)
                else null
            Native.attach(fresh.descriptor.fd, next.ids, external)
            lease = fresh
            plan = next
            if (applied.mode.vpn) old?.close()
            log(
                "",
                "info",
                "${applied.mode.title} 已就绪，${next.addresses.size} 个地址，${next.routes.size} 条路由",
            )
        } catch (e: Exception) {
            fresh.close()
            throw e
        }
    }

    private fun stopInstance(id: String) {
        powerLevels.remove(id)
        if (launched.remove(id) != null) Native.stop(id)
        paused.remove(id)
    }

    private fun stopNetwork(id: String) {
        if (desired.remove(id) != null) {
            stopInstance(id)
            log(id, "info", "网络已断开")
        }
    }

    private fun stopEverything() {
        if (nativeReady) runCatching { Native.request("clear") }
        desired.clear()
        launched.clear()
        powerLevels.clear()
        paused.clear()
        startup = false
    }

    private fun finishSession() {
        diagnostics = "inactive"
        if (lastStart != 0) {
            checkpoint()
            QuickControls.refresh(this, 0, 0)
        }
        if (nativeReady) {
            runCatching { Native.request("clear") }
            Native.setProtector(null)
            nativeReady = false
        }
        lease?.close()
        lease = null
        plan = null
        lastStatus = JSONObject()
        lastPower = 0
        vpnMode = false
        runCatching { gateway?.close() }
        gateway = null
        if (monitorRegistered) {
            runCatching { cm.unregisterNetworkCallback(callback) }
            runCatching { unregisterReceiver(signals) }
            monitorRegistered = false
        }
        if (lastStart != 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(lastStart)
            lastStart = 0
        }
        lastNotify = ""
    }

    private fun report(e: Exception): String =
        when (e) {
            is OperationFailed,
            is IllegalArgumentException -> e.message?.take(120) ?: "请检查网络配置"
            is SecurityException -> "权限不足，请检查运行模式和 VPN 授权"
            else -> "无法更新网络（${e.javaClass.simpleName}）"
        }

    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            error("", report(e))
        }
    }

    private fun fail(id: String, reason: String) {
        stopNetwork(id)
        error(id, reason)
    }

    private fun error(id: String, reason: String) {
        failures[id] = reason
        log(id, "error", reason)
    }

    private fun log(
        id: String,
        level: String,
        message: String,
        at: Long = System.currentTimeMillis(),
    ) {
        if (
            events.lastOrNull()?.let {
                it.str("message") == message &&
                    it.str("id") == id &&
                    at - it.optLong("at") in 0..5000
            } == true
        )
            return
        if (events.size >= 160) events.removeFirst()
        events.addLast(
            JSONObject().put("at", at).put("id", id).put("level", level).put("message", message),
        )
    }

    private fun publish() {
        if (clients.isEmpty()) return
        val rows = lastStatus.array("rows").objects().associateBy { it.str("id") }
        val list = JSONArray()
        for ((id, p) in desired) {
            val row = rows[id]?.dup() ?: JSONObject().put("id", id)
            row.put("revision", p.revision)
                .put("since", launched[id] ?: 0)
                .put("pause", paused[id])
                .put("proxy", p.effectivePort(applied.mode))
                .put("attached", applied.mode == Mode.PROXY || plan?.ids?.contains(id) == true)
            list.put(row)
        }
        val packet =
            JSONObject()
                .put("rows", list)
                .put("errors", JSONObject(failures))
                .put("events", JSONArray(events.toList()))
                .put("seq", ++sequence)
                .put("time", lastPoll)
                .put("battery", currentBattery)
                .put("mode", applied.mode.name)
        val bytes = packet.toString().toByteArray()
        clients.removeAll { client ->
            try {
                // Keep every binder transaction well below the per-process IPC limit.
                val n = 96 * 1024
                for (start in bytes.indices step n) {
                    val end = min(start + n, bytes.size)
                    client.send(
                        Message.obtain(null, Protocol.SNAPSHOT).apply {
                            arg1 = start
                            arg2 = bytes.size
                            data =
                                Bundle().apply {
                                    putByteArray("value", bytes.copyOfRange(start, end))
                                }
                        },
                    )
                }
                false
            } catch (_: RemoteException) {
                true
            }
        }
    }

    internal fun openIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )

    private fun notification(content: String): Notification {
        val stop =
            PendingIntent.getService(
                this,
                9,
                Protocol.intent(this, Protocol.END),
                PendingIntent.FLAG_IMMUTABLE,
            )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle("EasyTier")
            .setContentText(content)
            .setContentIntent(openIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(null, "全部断开", stop).build())
            .build()
    }

    private fun revoked() {
        handler.post {
            if (!vpnMode) return@post
            log("", "warn", "系统 VPN 权限已撤销")
            stopEverything()
            finishSession()
            publish()
        }
    }

    override fun onDestroy() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        handler.post {
            stopEverything()
            finishSession()
            worker.quitSafely()
        }
        super.onDestroy()
    }

    private companion object {
        const val RESTORE = "restore"
        const val CHANNEL = "mesh"
        const val NOTICE = 108
    }
}
