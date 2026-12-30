package io.github.akagiyui.easytier.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.UserManager
import androidx.core.content.ContextCompat
import io.github.akagiyui.easytier.model.Vault
import kotlin.concurrent.thread

object Protocol {
    const val WATCH = "io.github.akagiyui.easytier.WATCH"
    const val START = "run"
    const val STOP = "stop"
    const val RESTART = "restart"
    const val AUTO = "auto"
    const val END = "stopAll"
    const val SUBSCRIBE = 1
    const val UNSUBSCRIBE = 2
    const val SNAPSHOT = 3
    const val REFRESH = 4
    const val SYNC = 5
    const val CLEAR_LOGS = 6
    const val CLIENT_CONFIG = 7

    fun intent(context: Context, action: String, id: String = "") =
        Intent(context, TunnelService::class.java).setAction(action).putExtra("id", id)

    fun send(context: Context, action: String, id: String = "") {
        ContextCompat.startForegroundService(context, intent(context, action, id))
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (
            intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
        )
            return
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
        val pending = goAsync()
        thread {
            try {
                val settings = Vault(context).read()
                if (
                    settings.onBoot &&
                        settings.networks.any { it.auto } &&
                        (!settings.mode.vpn || VpnService.prepare(context) == null)
                ) {
                    Protocol.send(context, Protocol.AUTO)
                }
            } catch (_: Exception) {
                // Android may restrict foreground launches or lock the key store at boot.
            } finally {
                pending.finish()
            }
        }
    }
}
