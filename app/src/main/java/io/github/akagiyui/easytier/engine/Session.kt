package io.github.akagiyui.easytier.engine

import android.content.Context
import android.util.AtomicFile
import io.github.akagiyui.easytier.model.*
import java.io.File
import org.json.JSONObject

/** Only identifiers and applied revisions. Never silently activate an edited profile on restart. */
internal data class Session(val mode: Mode, val revisions: Map<String, Long>) {
    fun restore(settings: Settings): List<Network> {
        if (settings.mode != mode) return emptyList()
        return revisions.mapNotNull { (id, rev) ->
            settings.find(id)?.takeIf { it.revision == rev }
        }
    }

    fun encode(): String =
        JSONObject().put("mode", mode.name).put("active", JSONObject(revisions)).toString()

    companion object {
        fun decode(value: String): Session {
            val raw = JSONObject(value)
            val active = raw.getJSONObject("active")
            require(active.length() in 1..12)
            return Session(
                Mode.valueOf(raw.getString("mode")),
                active.keys().asSequence().associateWith { active.getLong(it) },
            )
        }
    }
}

/** Accessed only by the :engine controller thread. A normal launch never restores this file. */
internal class SessionJournal(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "running.v1"))
    private var current: Session? = null

    fun read() = runCatching { Session.decode(file.readFully().decodeToString()) }.getOrNull()

    fun update(mode: Mode, networks: Collection<Network>) {
        if (networks.isEmpty()) {
            if (current != null || file.baseFile.exists()) file.delete()
            current = null
            return
        }
        val session = Session(mode, networks.associate { it.id to it.revision })
        if (current == session) return
        val output = file.startWrite()
        try {
            output.write(session.encode().toByteArray())
            file.finishWrite(output)
            current = session
        } catch (e: Exception) {
            file.failWrite(output)
            file.delete()
            current = null
            throw e
        }
    }
}
