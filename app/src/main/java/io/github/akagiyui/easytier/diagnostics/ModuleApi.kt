package io.github.akagiyui.easytier.diagnostics

import io.github.akagiyui.easytier.engine.OperationFailed
import io.github.akagiyui.easytier.model.*
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject

internal data class ModuleNetwork(
    val id: String,
    val name: String,
    val online: Boolean,
    val desired: Boolean,
    val pending: Boolean,
    val peerCount: Int,
)

internal enum class ModuleAction(val op: String, val verb: String) {
    LIST("list", "读取"),
    START("start", "连接"),
    STOP("stop", "断开"),
    RESTART("restart", "重连"),
}

/** Explicit controller for the optional module. No raw shell command or secret-bearing RPC. */
internal object ModuleApi {
    private const val directory = "/data/adb/modules/easytier_mobile"
    private val key = Regex("[A-Fa-f0-9]{16}")
    private const val LIMIT = 2 * 1024 * 1024

    fun payload(operation: ModuleAction, id: String): String {
        val obj = JSONObject().put("op", operation.op)
        if (operation != ModuleAction.LIST) {
            require(key.matches(id))
            obj.put("id", id)
        } else require(id.isEmpty())
        return Base64.getEncoder().encodeToString(obj.toString().toByteArray())
    }

    fun parse(response: String): List<ModuleNetwork> {
        val obj = JSONObject(response)
        if (obj.has("error")) throw OperationFailed("模块拒绝操作，请在模块管理器检查运行状态与路由冲突")
        val rows = obj.getJSONArray("rows")
        require(rows.length() <= 128)
        return rows.objects().map { row ->
            val profile = row.getJSONObject("profile")
            val id = profile.getString("id")
            require(key.matches(id))
            ModuleNetwork(
                id,
                profile
                    .getString("name")
                    .filterNot { it.isISOControl() }
                    .take(80)
                    .ifBlank { "模块网络" },
                row.optBoolean("running"),
                row.optBoolean("desired"),
                row.optBoolean("pending"),
                row.optInt("total"),
            )
        }
    }

    fun run(operation: ModuleAction, id: String = ""): List<ModuleNetwork> {
        val data = payload(operation, id)
        val cmd =
            "test ! -e $directory/disable && test ! -e $directory/remove && exec $directory/bin/easytier-manager call '$data'"
        val process = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val reader = Executors.newSingleThreadExecutor()
        try {
            process.outputStream.close()
            val result =
                reader.submit<String> {
                    process.inputStream.use { stream ->
                        val out = java.io.ByteArrayOutputStream()
                        val bytes = ByteArray(8192)
                        while (true) {
                            val count = stream.read(bytes)
                            if (count < 0) break
                            require(out.size() + count <= LIMIT)
                            out.write(bytes, 0, count)
                        }
                        out.toString("UTF-8")
                    }
                }
            if (!process.waitFor(35, TimeUnit.SECONDS) || process.exitValue() != 0)
                throw OperationFailed("未找到已启用的模块，或未获得 su 权限")
            return parse(result.get(2, TimeUnit.SECONDS))
        } finally {
            if (process.isAlive) process.destroy()
            reader.shutdownNow()
        }
    }
}
