package io.github.akagiyui.easytier

import android.app.Application
import android.content.*
import android.net.Uri
import android.os.*
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Export(val name: String, val text: String)

class AppModel(app: Application) : AndroidViewModel(app) {
    private val vault = Vault(app)
    private val context
        get() = getApplication<Application>()

    private val writes = Mutex()
    var settings by mutableStateOf(Settings())
        private set

    var loaded by mutableStateOf(false)
    var storeError by mutableStateOf(false)
    var snapshot by mutableStateOf(Snapshot())
        private set

    var connected by mutableStateOf(false)
        private set

    var draft: io.github.akagiyui.easytier.ui.Draft? = null
    var editing by mutableStateOf<Network?>(null)
    var busy by mutableStateOf(false)
        private set

    var initial = true
    val messages = Channel<String>(Channel.CONFLATED)
    val history = History()
    var pendingAction: Pair<String, String>? = null
    var filePickerOpen = false
    var exporting by mutableStateOf<Export?>(null)
    private var endpoint: Messenger? = null
    private var bound = false
    private var incoming = ByteArrayOutputStream()
    private var lastError = ""

    private val receiver =
        Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    if (msg.sendingUid != Process.myUid()) return
                    if (msg.what == Protocol.CLIENT_CONFIG) {
                        val conf = msg.data.getString("conf") ?: return notice("请先保存并重连以启用门户")
                        val address = msg.data.getString("address") ?: return
                        val lines =
                            conf.lines().joinToString("\n") {
                                if (it.startsWith("Endpoint = ")) "Endpoint = $address" else it
                            }
                        exporting = Export("easytier-wg.conf", lines)
                        return
                    }
                    if (msg.what != Protocol.SNAPSHOT) return
                    val bytes = msg.data.getByteArray("value") ?: return
                    if (msg.arg1 == 0) incoming = ByteArrayOutputStream()
                    if (msg.arg1 != incoming.size() || msg.arg2 !in 1..(16 * 1024 * 1024)) return
                    incoming.write(bytes)
                    if (incoming.size() == msg.arg2) {
                        val text = incoming.toString("UTF-8")
                        incoming.reset()
                        viewModelScope.launch {
                            val state =
                                withContext(Dispatchers.Default) {
                                    runCatching { Snapshot.decode(text) }.getOrNull()
                                } ?: return@launch
                            if (state.time in 1 until snapshot.time) return@launch
                            history.update(state)
                            snapshot = state
                            val error = state.errors.values.firstOrNull().orEmpty()
                            if (error.isNotBlank() && lastError != error) notice(error)
                            lastError = error
                            connected = true
                        }
                    }
                }
            },
        )
    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                endpoint = Messenger(binder)
                signal(Protocol.SUBSCRIBE)
            }

            override fun onServiceDisconnected(name: ComponentName) {
                endpoint = null
                connected = false
                snapshot = Snapshot()
            }

            override fun onBindingDied(name: ComponentName) {
                unbind()
                bind()
            }
        }

    init {
        load()
    }

    fun load() = viewModelScope.launch {
        storeError = false
        loaded = false
        try {
            settings = withContext(Dispatchers.IO) { vault.read() }
            loaded = true
        } catch (_: Exception) {
            storeError = true
        }
    }

    fun bind() {
        if (!bound)
            bound =
                context.bindService(
                    Protocol.intent(context, Protocol.WATCH),
                    connection,
                    Context.BIND_AUTO_CREATE,
                )
    }

    fun unbind() {
        if (!bound) return
        signal(Protocol.UNSUBSCRIBE)
        context.unbindService(connection)
        bound = false
        endpoint = null
        connected = false
    }

    override fun onCleared() {
        unbind()
    }

    fun signal(what: Int) {
        try {
            endpoint?.send(Message.obtain(null, what).apply { replyTo = receiver })
        } catch (_: RemoteException) {
            notice("网络服务正在重新连接")
        }
    }

    fun exportClient(p: Network, name: String, address: String) {
        val service = endpoint ?: return notice("请先连接网络")
        runCatching {
            service.send(
                Message.obtain(null, Protocol.CLIENT_CONFIG).apply {
                    data =
                        Bundle().apply {
                            putString("id", p.id)
                            putLong("revision", p.revision)
                            putString("name", name)
                            putString("address", address)
                        }
                    replyTo = receiver
                },
            )
        }
            .onFailure { notice("无法获取客户端配置") }
    }

    fun notice(text: String) {
        messages.trySend(text)
    }

    fun send(action: String, id: String = "") {
        runCatching { Protocol.send(context, action, id) }.onFailure { notice("未能启动服务，请检查后台运行权限") }
    }

    suspend fun persist(change: (Settings) -> Settings): Settings = writes.withLock {
        check(loaded) { "配置库尚未解锁" }
        val next = change(settings)
        try {
            withContext(Dispatchers.IO) { vault.write(next) }
        } catch (_: Exception) {
            throw OperationFailed("加密保存失败，原配置已保留")
        }
        settings = next
        signal(Protocol.SYNC)
        next
    }

    fun change(change: (Settings) -> Settings) {
        viewModelScope.launch { runCatching { persist(change) }.onFailure { notice(reason(it)) } }
    }

    fun remove(network: Network) {
        change { s ->
            require(network.id !in snapshot.rows) { "请先断开此网络" }
            s.copy(networks = s.networks.filterNot { it.id == network.id })
        }
    }

    fun save(network: Network, restart: Boolean, onError: (String) -> Unit, onSaved: () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    network.validate(settings.mode)
                    Native.format(network.config)
                }
                persist { it.save(network) }
                editing = null
                onSaved()
                if (restart) send(Protocol.RESTART, network.id) else notice("已保存 ${network.name}")
            } catch (e: Exception) {
                onError(reason(e))
            } finally {
                busy = false
            }
        }
    }

    fun import(uri: Uri) = importConfig { readDocument(context, uri, 128 * 1024) }

    fun importConfig(read: () -> String) {
        viewModelScope.launch {
            try {
                val fresh = Network.fresh("Android", settings.networks)
                val data =
                    withContext(Dispatchers.IO) {
                        val raw = read()
                        require(raw.toByteArray().size <= 128 * 1024) { "配置超过 128 KiB" }
                        val c = Native.parse(raw.removePrefix("\uFEFF"))
                        c.remove("instance_id")
                        if (c.str("hostname").isBlank()) c.put("hostname", "Android")
                        if (!c.has("listeners")) c.put("listeners", org.json.JSONArray())
                        if (
                            !c.has("dhcp") &&
                                c.str("ipv4").isBlank() &&
                                !c.dhcp6() &&
                                c.str("ipv6").isBlank()
                        )
                            c.put("dhcp", true)
                        c
                    }
                var label = data.label()
                var i = 2
                while (settings.networks.any { it.name == label }) label =
                    "${data.label()} (${i++})"
                data.put("instance_name", label)
                editing =
                    fresh.copy(
                        json = data.toString(),
                        id = UUID.randomUUID().toString(),
                        port = data.socksPort() ?: fresh.port,
                    )
            } catch (e: Exception) {
                notice(reason(e))
            }
        }
    }

    fun prepareExport(p: Network) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.Default) { Native.format(p.config) } }
                .onSuccess {
                    exporting = Export(p.name.replace(Regex("""[\\/:*?"<>|]"""), "_") + ".toml", it)
                }
                .onFailure { notice(reason(it)) }
        }
    }

    fun write(uri: Uri?) {
        filePickerOpen = false
        val data = exporting ?: return
        exporting = null
        if (uri == null) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                        it.write(data.text.toByteArray())
                    }
                }
                notice("已导出文件")
            } catch (_: Exception) {
                notice("无法写入所选位置")
            }
        }
    }
}

fun reason(t: Throwable) =
    when (t) {
        is OperationFailed,
        is IllegalArgumentException -> t.message?.take(150) ?: "请检查配置"
        else -> "操作失败，检查文件或选项后重试"
    }

fun readDocument(context: Context, uri: Uri, limit: Int): String {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请使用系统文件选择器" }
    return checkNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
        val result = ByteArrayOutputStream()
        val block = ByteArray(4096)
        while (true) {
            val n = stream.read(block)
            if (n < 0) break
            require(result.size() + n <= limit) { "文件超过 ${limit/1024} KiB" }
            result.write(block, 0, n)
        }
        result.toString("UTF-8")
    }
}
