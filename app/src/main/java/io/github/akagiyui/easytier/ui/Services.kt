package io.github.akagiyui.easytier.ui

import android.util.Base64
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.*
import io.github.akagiyui.easytier.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import java.net.URI
import java.security.SecureRandom
import org.json.JSONObject

@Composable
fun Dns(c: Node, mode: Mode) {
    val dns = c.child("dns")
    Panel {
        Title("Magic DNS")
        c.child("flags").Toggle("accept_dns", "接收网络 DNS", "通过设备名访问其他节点")
        if (!mode.vpn) Detail("当前模式不会修改 Android 系统 DNS。")
        dns.Input("domain", "默认域名", "et.net.")
    }
    Panel {
        Title("自定义解析")
        dns.Collection("zone", "区域", { JSONObject() }) { zone, _ ->
            zone.Input("origin", "区域域名", "example.org.")
            zone.Number("ttl", "默认 TTL · 秒")
            zone.Collection("records", "记录", { JSONObject().put("type", "A") }) { r, _ ->
                r.Input("name", "名称", "nas")
                r.Choice(
                    "type",
                    "记录类型",
                    listOf(
                        "A",
                        "AAAA",
                        "CNAME",
                        "PTR",
                        "TXT",
                        "MX",
                        "NS",
                        "SRV",
                        "SOA",
                        "CAA",
                        "HTTPS",
                        "SVCB",
                    ),
                )
                r.Input("value", "记录值")
                r.Number("ttl", "TTL · 秒")
            }
        }
    }
}

@Composable
fun Acl(acl: Node) {
    val group = acl.child("group")
    val actions = listOf("继续", "允许", "丢弃")
    Panel {
        Title("ACL 组")
        group.Collection("declares", "分组", { JSONObject() }) { g, _ ->
            g.Input("group_name", "组名")
            g.Input("group_secret", "组密钥", secret = true)
        }
        group.Multi("members", "本机加入的组", "每行一个组名")
    }
    Panel {
        Title("访问控制")
        Detail("每条规则链按优先级从高到低匹配。留空的条件不参与筛选。")
        acl.Collection(
            "chains",
            "规则链",
            { i ->
                JSONObject()
                    .put("enabled", true)
                    .put("name", "chain-${i+1}")
                    .put("chain_type", 1)
                    .put("default_action", 0)
            },
        ) { chain, _ ->
            chain.Toggle("enabled", "启用规则链")
            chain.Input("name", "规则链名称")
            chain.Input("description", "说明")
            chain.Enum("chain_type", "方向", listOf("入站", "出站", "转发"), 1)
            chain.Enum("default_action", "默认动作", actions)
            chain.Collection(
                "rules",
                "规则",
                { i ->
                    JSONObject()
                        .put("enabled", true)
                        .put("name", "rule-${i+1}")
                        .put("protocol", 5)
                        .put("priority", 100)
                        .put("action", 1)
                },
            ) { r, _ ->
                r.Toggle("enabled", "启用规则")
                r.Input("name", "规则名称")
                r.Input("description", "说明")
                r.Number("priority", "优先级", "0–65535")
                r.Enum("protocol", "协议", listOf("TCP", "UDP", "ICMP", "ICMPv6", "全部"), 1)
                r.Enum("action", "动作", actions)
                r.Multi("source_ips", "源 IP 或网段", "每行一个")
                r.Multi("destination_ips", "目标 IP 或网段", "每行一个")
                r.Multi("source_ports", "源端口", "单端口或范围，如 1000-2000")
                r.Multi("ports", "目标端口", "单端口或范围，如 443")
                r.Multi("source_groups", "源组", "每行一个")
                r.Multi("destination_groups", "目标组", "每行一个")
                r.Toggle("stateful", "跟踪连接状态")
                r.Number("rate_limit", "速率上限 · 包/秒", "0 表示不限制")
                r.Number("burst_limit", "突发包数上限")
            }
        }
    }
}

@Composable
fun Portal(c: Node, vm: AppModel) {
    val portal = c.child("vpn_portal_config")
    val enabled = c.sub("vpn_portal_config") != null && portal.bool("enabled", true)
    var export by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    val id = c.d.original.id
    val ready =
        vm.snapshot.rows[id]?.let { it.ready && it.revision == c.d.original.revision } == true
    Panel {
        Title("WireGuard 门户")
        Toggle("启用门户", enabled, "允许 WireGuard 客户端加入本网络") {
            portal.set("enabled", it)
            if (it && portal.str("wireguard_listen").isBlank())
                portal.set("wireguard_listen", "0.0.0.0:51820")
            if (it && portal.str("wireguard_private_key").isBlank()) {
                val key = ByteArray(32)
                SecureRandom().nextBytes(key)
                portal.set("wireguard_private_key", Base64.encodeToString(key, Base64.NO_WRAP))
                key.fill(0)
            }
        }
        if (enabled) {
            portal.Input("wireguard_listen", "UDP 监听地址", "0.0.0.0:51820")
            portal.Input("wireguard_private_key", "门户私钥", secret = true)
            Detail("首次开启时自动生成。更换私钥后需重新导出所有客户端配置。")
        }
    }
    if (enabled)
        Panel {
            Title("客户端")
            Detail("使用单独的虚拟网段。保存并连接网络后可导出客户端配置。")
            portal.Collection("clients", "客户端", { JSONObject() }) { client, _ ->
                client.Input("name", "客户端名称")
                client.Input("virtual_ip", "客户端地址", "198.51.100.2/24")
                client.Multi("groups", "ACL 组", "每行一个")
                OutlinedButton(
                    onClick = { export = client.str("name") },
                    enabled = ready && !c.d.dirty && client.str("name").isNotEmpty(),
                ) {
                    Glyph(IconPath.EXPORT, 18.dp)
                    Text(" 导出客户端配置")
                }
            }
        }
    if (export != "") {
        val endpoint = runCatching { URI("udp://$address") }.getOrNull()
        val valid =
            endpoint?.host != null &&
                endpoint.host !in setOf("0.0.0.0", "[::]") &&
                endpoint.port in 1..65535 &&
                endpoint.userInfo == null &&
                endpoint.rawAuthority == address
        AlertDialog(
            onDismissRequest = { export = "" },
            title = { Text("导出 $export") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Detail("请填写客户端能到达的地址。导出的文件中包含此客户端的私钥，请妥善保存。")
                    Field("门户地址", address, "vpn.example.org:51820") { address = it }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.exportClient(c.d.original, export, address)
                        export = ""
                    },
                    enabled = valid,
                ) {
                    Text("导出")
                }
            },
            dismissButton = { TextButton(onClick = { export = "" }) { Text("取消") } },
        )
    }
}
