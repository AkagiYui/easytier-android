package io.github.akagiyui.easytier.engine

import android.content.*
import android.net.VpnService
import android.os.Binder
import android.os.IBinder
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Android unbinds its VPN service when the TUN disappears. Keep the OS binding separate from the
 * started foreground controller so that an interface teardown cannot cancel restoration of the
 * user's session. Both live in :engine.
 */
class VpnGateway : VpnService() {
    internal inner class Local : Binder() {
        val service
            get() = this@VpnGateway
    }

    @Volatile internal var onRevoked: (() -> Unit)? = null

    override fun onBind(intent: Intent): IBinder? =
        if (intent.action == BIND_LOCAL) Local() else super.onBind(intent)

    override fun onRevoke() {
        onRevoked?.invoke()
    }

    companion object {
        internal const val BIND_LOCAL = "io.github.akagiyui.easytier.BIND_LOCAL"
    }
}

/** Only the controller's background thread waits here. Binding callbacks run on main. */
internal class GatewayLease(private val owner: Context, private val revoke: () -> Unit) :
    ServiceConnection, Closeable {
    private val bound = CountDownLatch(1)
    @Volatile private var gateway: VpnGateway? = null
    @Volatile private var closed = false
    private var requested = false
    val service
        get() = gateway ?: throw OperationFailed("无法绑定系统 VPN 接口")

    fun connect() {
        requested =
            owner.bindService(
                Intent(owner, VpnGateway::class.java).setAction(VpnGateway.BIND_LOCAL),
                this,
                Context.BIND_AUTO_CREATE,
            )
        if (!requested || !bound.await(5, TimeUnit.SECONDS) || gateway == null)
            throw OperationFailed("等待系统 VPN 服务超时")
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (closed) return
        gateway = (binder as? VpnGateway.Local)?.service?.apply { onRevoked = revoke }
        bound.countDown()
    }

    override fun onServiceDisconnected(name: ComponentName) {
        gateway = null
        if (!closed) revoke()
    }

    override fun close() {
        closed = true
        gateway?.onRevoked = null
        gateway = null
        if (requested) owner.unbindService(this)
    }
}
