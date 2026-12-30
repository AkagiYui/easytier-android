package io.github.akagiyui.easytier.engine

import io.github.akagiyui.easytier.model.*
import org.json.JSONArray
import org.json.JSONObject

class OperationFailed(message: String) : Exception(message)

object Native {
    init {
        System.loadLibrary("et_android")
    }

    @JvmStatic private external fun call(json: String): String

    @JvmStatic external fun setProtector(service: TunnelService?): Boolean

    fun request(op: String, args: JSONObject = JSONObject()): JSONObject {
        val reply = JSONObject(call(args.put("op", op).toString()))
        if (reply.has("error")) throw OperationFailed(reply.getString("error"))
        return reply.getJSONObject("data")
    }

    fun parse(toml: String) = request("parse", JSONObject().put("toml", toml))

    fun format(c: JSONObject) = request("format", JSONObject().put("config", c)).getString("toml")

    fun start(p: Network, mode: Mode) {
        request(
            "start",
            JSONObject()
                .put("id", p.id)
                .put("config", p.config)
                .put("password", p.proxyPassword)
                .put("tcp", JSONArray(Network.servicePorts(p.inboundTcp)))
                .put("udp", JSONArray(Network.servicePorts(p.inboundUdp)))
                .put("proxyOnly", mode == Mode.PROXY)
                .put("port", p.effectivePort(mode)),
        )
    }

    fun stop(id: String) {
        request("stop", JSONObject().put("id", id))
    }

    fun attach(fd: Int, ids: List<String>, uplink: JSONObject? = null) {
        val response =
            request(
                "attach",
                JSONObject().put("fd", fd).put("ids", JSONArray(ids)).put("uplink", uplink),
            )
        if (
            response.array("rejected").length() > 0 ||
                response.array("instance_ids").strings().toSet() != ids.toSet()
        )
            throw OperationFailed("有网络未能接入网卡，请核对虚拟网段")
    }
}
