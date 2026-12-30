package io.github.akagiyui.easytier

import io.github.akagiyui.easytier.engine.*
import io.github.akagiyui.easytier.model.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DataTest {
    private fun row(id: String, received: Long, started: Long = 1): Running {
        val peer =
            Peer(
                "1",
                "node",
                "192.0.2.8",
                "",
                1,
                "",
                12.0,
                0.02,
                received,
                received * 2,
                "2.7.2",
                "",
                listOf(Link("udp", "udp://203.0.113.5:11010", "", true)),
                emptyList(),
            )
        return Running(
            id,
            1,
            started,
            "Running",
            "",
            true,
            "192.0.2.2",
            "",
            0,
            0,
            "2",
            1,
            listOf(peer),
        )
    }

    @Test
    fun rateSumsIndependentPeerCountersAndIgnoresRestarts() {
        val h = History()
        fun sample(at: Long, vararg rows: Running) {
            h.update(Snapshot(time = at, rows = rows.associateBy { it.id }))
        }
        sample(1000, row("a", 50), row("b", 200))
        sample(3000, row("a", 150), row("b", 500))
        val both = h.list("").last()
        assertEquals(200.0, both.rx, 0.001)
        assertEquals(400.0, both.tx, 0.001)
        assertEquals(2, both.direct)
        assertEquals(50.0, h.list("a").last().rx, 0.001)
        sample(4000, row("a", 600, 4000), row("b", 1))
        assertEquals(0.0, h.list("").last().rx, 0.001)
        assertEquals(1, h.list("a").size)
        sample(5000, row("a", 625, 4000))
        assertTrue(h.list("b").isEmpty())
        assertEquals(25.0, h.list("").last().rx, 0.001)
        sample(930000, row("a", 880, 4000))
        assertEquals(1, h.list("").size)
        assertEquals(0.0, h.list("").last().rx, 0.001)
        sample(935000)
        assertTrue(h.list("").isEmpty())
    }

    @Test
    fun endpointsAndMissingAddressStaySearchable() {
        val remote = row("a", 0).peers.single().copy(ip = "", ipv6 = "")
        assertTrue(remote.matches("203.0.113.5"))
        assertTrue(remote.matches("UDP"))
        assertEquals("", remote.address)
        assertTrue(remote.links.single().local.isEmpty())
    }

    @Test
    fun onlyExplicitExitCanOwnTheDefaultRoute() {
        val n = Network.fresh("Android", emptyList())
        val tun =
            JSONObject()
                .put("instance_ids", JSONArray(listOf(n.id)))
                .put("addresses", JSONArray(listOf("192.0.2.2/24")))
                .put("routes", JSONArray(listOf("0.0.0.0/0", "192.0.2.0/24", "::/0")))
        assertEquals(listOf("192.0.2.0/24"), Plan.from(tun, listOf(n), Mode.VPN)!!.routes)
        assertNull(Plan.from(tun, listOf(n), Mode.PROXY))
        val exit =
            n.copy(json = n.config.put("exit_nodes", JSONArray(listOf("192.0.2.1"))).toString())
        assertTrue(Plan.from(tun, listOf(exit), Mode.VPN)!!.exit)
        assertThrows(OperationFailed::class.java) { Plan.from(tun, listOf(exit), Mode.ROOT) }
    }
}
