package io.github.akagiyui.easytier

import io.github.akagiyui.easytier.diagnostics.*
import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PolicyTest {
    private val credential = Network.newPassword()

    private fun profile(
        label: String = "Home",
        others: List<Network> = emptyList(),
        ip: String = "",
    ): Network {
        val p = Network.fresh("Android", others)
        val c = p.config
        c.put("instance_name", label)
            .getJSONObject("network_identity")
            .put("network_name", "Lab")
            .put("network_secret", credential)
        if (ip.isNotEmpty()) c.put("dhcp", false).put("ipv4", ip)
        return p.copy(json = c.toString())
    }

    private fun Network.modify(body: (JSONObject) -> Unit): Network =
        copy(json = config.also(body).toString())

    @Test
    fun roundTripAndRevisionBoundary() {
        val p = profile()
        val settings =
            Settings(
                    mode = Mode.PROXY,
                    appRule = AppRule.INCLUDE,
                    apps = setOf("com.example.browser"),
                )
                .save(p)
        val saved = Settings.decode(settings.encode())
        assertEquals(settings, saved)
        val next =
            p.copy(auto = true, policy = Policy.IDLE, wifi = true, idleMinutes = 20, minBattery = 5)
        assertEquals(1L, saved.save(next).find(p.id)!!.revision)
        val modified = saved.save(next.copy(port = 19080))
        assertEquals(2L, modified.find(p.id)!!.revision)
        assertEquals(2L, modified.save(modified.find(p.id)!!).find(p.id)!!.revision)
        assertThrows(IllegalArgumentException::class.java) { settings.save(profile()) }
        assertThrows(IllegalArgumentException::class.java) { Settings.decode("""{"schema":2}""") }
    }

    @Test
    fun portsAvoidExistingConfigurationsAndConflictsArePerProtocol() {
        val a = profile()
        val b = profile("Office", listOf(a))
        assertEquals(1080, a.port)
        assertEquals(1081, b.port)
        assertEquals("tcp://0.0.0.0:11011", b.config.array("listeners").getString(0))
        assertNull(a.conflicts(b, Mode.VPN))
        assertNotNull(a.conflicts(b.copy(port = a.port), Mode.PROXY))
        assertNull(a.conflicts(b.copy(port = a.port), Mode.VPN))
        val udp = a.modify { it.put("listeners", JSONArray(listOf("udp://0.0.0.0:4430"))) }
        val tcp = b.modify { it.put("listeners", JSONArray(listOf("tcp://127.0.0.1:4430"))) }
        assertNull(udp.conflicts(tcp, Mode.VPN))
        assertNotNull(
            udp.conflicts(
                tcp.modify { it.put("listeners", JSONArray(listOf("quic://127.0.0.1:4430"))) },
                Mode.VPN,
            ),
        )
    }

    @Test
    fun rejectsInvalidVirtualAddressesAndUnderstandsBothFamilies() {
        for (bad in
            listOf(
                "127.0.0.1",
                "224.1.2.3",
                "192.0.2.256/24",
                "192.0.2.2/33",
                "10.0/24",
                "0.0.0.0/0",
                "host.example",
            )) {
            assertThrows(IllegalArgumentException::class.java) {
                profile(ip = bad).validate(Mode.VPN)
            }
        }
        val a = profile(ip = "192.0.2.8/24")
        val b = profile("Office", listOf(a), "192.0.2.180/25")
        assertNotNull(a.conflicts(b, Mode.VPN))
        assertNull(a.conflicts(b, Mode.PROXY))
        assertEquals(ipv4Range("192.0.2.0/24"), ipv4Range("192.0.2.2/32"))
        val v6 = a.modify { it.put("ipv6", "fd00:5::1/64") }
        val both = b.modify { it.put("ipv4", "203.0.113.2/24").put("ipv6", "fd00:5::2/80") }
        assertNotNull(v6.conflicts(both, Mode.ROOT))
        val auto6 = both.modify {
            it.remove("ipv4")
            it.remove("ipv6")
            it.put("dhcpv6", "fd00:5::/64")
        }
        auto6.validate(Mode.VPN)
        assertThrows(IllegalArgumentException::class.java) {
            auto6.modify { it.put("ipv6", "fd00::1/64") }.validate(Mode.VPN)
        }
    }

    @Test
    fun perNetworkPowerGates() {
        val p = profile()
        val screenOff = Conditions(false, false, 65, true)
        assertTrue(screenOff.saving(p))
        assertFalse(screenOff.copy(interactive = true).saving(p))
        assertFalse(screenOff.copy(plugged = true).saving(p))
        assertFalse(screenOff.saving(p.copy(policy = Policy.ONLINE)))
        assertTrue(screenOff.saving(p.copy(policy = Policy.IDLE)))
        assertNull(screenOff.pause(p))
        assertNotNull(screenOff.copy(wifi = false).pause(p.copy(wifi = true)))
        assertNotNull(screenOff.copy(percent = 15).pause(p))
        assertNull(screenOff.copy(percent = 5, plugged = true).pause(p))
        assertNull(screenOff.copy(percent = -1).pause(p))
        assertNotNull(screenOff.pause(p.copy(policy = Policy.CHARGING)))
        assertNull(screenOff.copy(plugged = true).pause(p.copy(policy = Policy.CHARGING)))
    }

    @Test
    fun recoverySkipsChangedRemovedAndSwitchedProfiles() {
        val a = profile()
        val b = profile("Studio", listOf(a))
        val saved = Settings(networks = listOf(a, b))
        val text = Session(Mode.VPN, mapOf(a.id to a.revision, b.id to b.revision)).encode()
        assertFalse(text.contains(credential))
        assertFalse(text.contains(a.proxyPassword))
        val journal = Session.decode(text)
        assertEquals(2, journal.restore(saved).size)
        assertEquals(listOf(a), journal.restore(saved.copy(networks = listOf(a))).toList())
        assertEquals(listOf(b), journal.restore(saved.save(a.copy(port = 5700))))
        assertTrue(journal.restore(saved.copy(mode = Mode.ROOT)).isEmpty())
    }

    @Test
    fun integrationExportOnlyIncludesLocalCredentialsAndScopedRoutes() {
        val p =
            profile(ip = "192.0.2.20/24").modify {
                it.put("routes", JSONArray(listOf("203.0.113.55/25", "0.0.0.0/0")))
            }
        val untrusted =
            listOf(
                "host.invalid/24",
                "198.51.100.2/26",
                "192.0.2.9/24",
                "::/0",
                "10.5.0.5/24\n  - MATCH,OTHER",
            )
        assertEquals(
            setOf("192.0.2.0/24", "203.0.113.0/25", "198.51.100.0/26"),
            p.ranges("", untrusted),
        )
        val yaml = p.mihomo("", untrusted)
        assertFalse(yaml.contains("OTHER"))
        assertTrue(yaml.contains("udp: true"))
        for (value in listOf(yaml, p.singBox(), p.socksUri())) {
            assertTrue(value.contains("127.0.0.1"))
            assertTrue(value.contains(p.proxyPassword))
            assertFalse(value.contains(credential))
        }
        val socks = JSONObject(p.singBox()).getJSONArray("outbounds").getJSONObject(1)
        assertEquals("socks", socks.getString("type"))
        assertEquals(1080, socks.getInt("server_port"))
        assertEquals(listOf(80, 443), Network.servicePorts("80, 443，80"))
        assertThrows(IllegalArgumentException::class.java) { Network.servicePorts("0,80") }
        assertThrows(IllegalArgumentException::class.java) {
            p.copy(inboundTcp = p.port.toString()).validate(Mode.PROXY)
        }
    }

    @Test
    fun externalModeRequiresAValidLocalUpstream() {
        val c = Uplink(app = "com.example.upstream")
        c.validate()
        for (bad in
            listOf(
                c.copy(user = "user"),
                c.copy(app = ""),
                c.copy(port = 0),
                c.copy(dns = "127.0.0.1"),
                c.copy(dns = "::1"),
            )) {
            assertThrows(IllegalArgumentException::class.java) { bad.validate() }
        }
    }

    @Test
    fun magiskBridgeOnlyAcceptsKnownVerbsAndProfileIds() {
        val id = "0011223344556677"
        val data = ModuleApi.payload(ModuleAction.START, id)
        assertTrue(data.matches(Regex("[A-Za-z0-9+/=]+")))
        val command = JSONObject(Base64.getDecoder().decode(data).decodeToString())
        assertEquals("start", command.str("op"))
        assertEquals(id, command.str("id"))
        assertThrows(IllegalArgumentException::class.java) {
            ModuleApi.payload(ModuleAction.STOP, "invalid profile id")
        }
        val result =
            ModuleApi.parse(
                """{"rows":[{"profile":{"name":"Test","id":"$id"},"running":true,"total":2}]}""",
            )
        assertEquals(2, result.single().peerCount)
        assertTrue(result.single().online)
        assertThrows(OperationFailed::class.java) {
            ModuleApi.parse("""{"error":"temporary failure"}""")
        }
    }
}
