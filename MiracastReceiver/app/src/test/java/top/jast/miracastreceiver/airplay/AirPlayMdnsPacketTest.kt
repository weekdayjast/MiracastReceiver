package top.jast.miracastreceiver.airplay

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class AirPlayMdnsPacketTest {
    private val records = AirPlayMdnsPacket(listOf(
        AirPlayMdnsPacket.Service("客厅.TV (2)", "_airplay._tcp", 7000,
            mapOf("features" to "0x123".toByteArray())),
        AirPlayMdnsPacket.Service("AABBCCDDEEFF@客厅.TV", "_raop._tcp.", 7000,
            mapOf("cn" to "0,1,2,3".toByteArray()))), "10.0.0.10", "aabbccddeeff")

    @Test fun multicastAndQuQueriesUseCorrectDestinations() {
        val multicast = records.query(query("_airplay", "_tcp", "local"), 5353)!!
        assertFalse(multicast.unicast)
        assertEquals(0, multicast.id)
        assertTrue(multicast.questions.isEmpty())
        assertTrue(records.query(query("_raop", "_tcp", "local", qu = true), 5353)!!.unicast)
        assertNotNull(records.query(query("_services", "_dns-sd", "_udp", "local"), 5353))
        assertNull(records.query(query("_googlecast", "_tcp", "local"), 5353))
    }

    @Test fun legacyReplyEchoesIdAndQuestionsWithShortTtlAndNoCacheFlush() {
        val q = records.query(query("_airplay", "_tcp", "local"), 45678)!!
        val reply = records.response(query = q)
        assertTrue(q.unicast)
        assertEquals(0x1234, word(reply, 0))
        assertEquals(1, word(reply, 4))
        var at = skipName(reply, 12) + 4
        repeat(word(reply, 6)) {
            at = skipName(reply, at)
            assertEquals(1, word(reply, at + 2))
            assertEquals(10, word(reply, at + 6))
            at += 10 + word(reply, at + 8)
        }
        assertEquals(reply.size, at)
    }

    @Test fun answersContainBothServicesExactTxtEthernetAddressAndSingleLabelDisplayName() {
        val reply = records.response()
        assertEquals(9, word(reply, 6))
        var at = 12
        val types = mutableListOf<Int>()
        repeat(9) {
            val ownerStart = at
            at = skipName(reply, at)
            val type = word(reply, at)
            types += type
            val length = word(reply, at + 8)
            val data = reply.copyOfRange(at + 10, at + 10 + length)
            if (type == 33) {
                assertEquals(7000, word(data, 4))
                val labelSize = reply[ownerStart].toInt() and 255
                val label = reply.copyOfRange(ownerStart + 1, ownerStart + 1 + labelSize).toString(Charsets.UTF_8)
                assertTrue(label.contains("客厅.TV"))
            }
            if (type == 1) assertArrayEquals(byteArrayOf(10, 0, 0, 10), data)
            if (type == 16) assertTrue(data.toString(Charsets.UTF_8).contains(if (types.count { it == 16 } == 1) "features=0x123" else "cn=0,1,2,3"))
            at += 10 + length
        }
        assertEquals(listOf(12, 12, 33, 16, 12, 12, 33, 16, 1), types)
        assertEquals(reply.size, at)
    }

    @Test fun goodbyeHasZeroTtlAndResponsesAreNeverTreatedAsQueries() {
        val reply = records.response(ttl = 0)
        assertNull(records.query(reply, 5353))
        var at = 12
        repeat(word(reply, 6)) {
            at = skipName(reply, at)
            assertEquals(0, word(reply, at + 4)); assertEquals(0, word(reply, at + 6))
            at += 10 + word(reply, at + 8)
        }
    }

    @Test fun malformedAndCyclicCompressionPacketsAreIgnored() {
        for (size in 0..11) assertNull(records.query(ByteArray(size), 5353))
        val cyclic = byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0,
            0xc0.toByte(), 12, 0, 12, 0, 1)
        assertNull(records.query(cyclic, 5353))
        val truncated = query("_airplay", "_tcp", "local").dropLast(1).toByteArray()
        assertNull(records.query(truncated, 5353))
    }

    @Test fun onlyOtherSrvTargetsAreRecognizedAsSystemAdvertisements() {
        val system = AirPlayMdnsPacket(listOf(
            AirPlayMdnsPacket.Service("客厅.TV (2)", "_airplay._tcp", 7000, emptyMap()),
            AirPlayMdnsPacket.Service("AABBCCDDEEFF@客厅.TV", "_raop._tcp.", 7000, emptyMap())),
            "10.0.0.10", "android-system")
        assertEquals(setOf("_airplay._tcp", "_raop._tcp."), records.systemServices(system.response()))
        assertTrue(records.systemServices(records.response()).isEmpty())
        assertTrue(records.systemServices(system.response(ttl = 0)).isEmpty())
        assertTrue(records.systemServices(byteArrayOf(0, 1)).isEmpty())
        val probe = records.discoveryQuery()
        assertEquals(2, word(probe, 4))
        assertFalse(records.query(probe, 5353)!!.unicast)
    }

    private fun query(vararg labels: String, qu: Boolean = false): ByteArray = ByteArrayOutputStream().apply {
        DataOutputStream(this).apply {
            writeShort(0x1234); writeShort(0); writeShort(1); writeInt(0); writeShort(0)
            labels.forEach { val data = it.toByteArray(); writeByte(data.size); write(data) }
            writeByte(0); writeShort(12); writeShort(if (qu) 0x8001 else 1)
        }
    }.toByteArray()

    private fun skipName(data: ByteArray, start: Int): Int {
        var at = start
        while (data[at].toInt() != 0) at += (data[at].toInt() and 255) + 1
        return at + 1
    }
    private fun word(data: ByteArray, at: Int) =
        ((data[at].toInt() and 255) shl 8) or (data[at + 1].toInt() and 255)
}
