package io.github.akagiyui.easytier.engine

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import io.github.akagiyui.easytier.MainActivity
import io.github.akagiyui.easytier.R
import io.github.akagiyui.easytier.model.Vault

/** The tile, widget provider and service live in :engine. No profile data enters a RemoteViews. */
internal object QuickControls {
    @Volatile
    var sessions = 0
        private set

    @Volatile private var running = 0
    val text
        get() =
            when {
                sessions == 0 -> "未连接"
                running == 0 -> "等待连接"
                else -> "$running 个网络运行中"
            }

    fun refresh(
        context: Context,
        count: Int = sessions,
        ready: Int = running,
        force: Boolean = false,
    ) {
        if (!force && sessions == count && running == ready) return
        sessions = count
        running = ready
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, NetworkTile::class.java),
            )
            val widgets = AppWidgetManager.getInstance(context)
            val ids = widgets.getAppWidgetIds(ComponentName(context, NetworkWidget::class.java))
            if (ids.isNotEmpty()) draw(context, widgets, ids)
        }
    }

    fun canStart(context: Context): Boolean = runCatching {
        val settings = Vault(context).read()
        settings.networks.any { it.auto } &&
            (!settings.mode.vpn || VpnService.prepare(context) == null)
    }
        .getOrDefault(false)

    fun launch(context: Context) =
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun open(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 1, launch(context), PendingIntent.FLAG_IMMUTABLE)

    fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val action =
            when {
                sessions > 0 -> Protocol.END
                canStart(context) -> Protocol.AUTO
                else -> null
            }
        val views = RemoteViews(context.packageName, R.layout.widget)
        views.setTextViewText(R.id.status, text)
        views.setOnClickPendingIntent(R.id.card, open(context))
        views.setTextViewText(
            R.id.toggle,
            when (action) {
                Protocol.END -> "全部断开"
                Protocol.AUTO -> "自动连接"
                else -> "打开应用"
            },
        )
        val intent =
            if (action == null) open(context)
            else
                PendingIntent.getForegroundService(
                    context,
                    2,
                    Protocol.intent(context, action),
                    PendingIntent.FLAG_IMMUTABLE,
                )
        views.setOnClickPendingIntent(R.id.toggle, intent)
        manager.updateAppWidget(ids, views)
    }
}

class NetworkWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val token = goAsync()
        kotlin.concurrent.thread {
            try {
                QuickControls.draw(context, manager, ids)
            } finally {
                token.finish()
            }
        }
    }
}

class NetworkTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (QuickControls.sessions > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) subtitle = QuickControls.text
            contentDescription = "EasyTier，" + QuickControls.text
            updateTile()
        }
    }

    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { toggle() }
        } else toggle()
    }

    // API 26–33 only have the Intent overload.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun toggle() {
        runCatching {
            when {
                QuickControls.sessions > 0 -> Protocol.send(this, Protocol.END)
                QuickControls.canStart(this) -> Protocol.send(this, Protocol.AUTO)
                Build.VERSION.SDK_INT >= 34 -> startActivityAndCollapse(QuickControls.open(this))
                else -> startActivityAndCollapse(QuickControls.launch(this))
            }
        }
            .onFailure { QuickControls.open(this).send() }
    }
}
