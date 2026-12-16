package top.jast.miracastreceiver.dlna

import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SsdpServerTest {
    private val server = SsdpServer(ContextWrapper(null), "test", "127.0.0.1")

    @Test
    fun moonTvDiscoveryWithMixedLineEndings() {
        val renderer = "urn:schemas-upnp-org:device:MediaRenderer:1"
        val search = "M-SEARCH * HTTP/1.1\nST: $renderer\nHOST: 239.255.255.250:1900\n" +
            "MX: 3\nMAN: \"ssdp:discover\"\r\n\n"
        assertEquals(renderer, server.extractSearchTarget(search))
    }

    @Test
    fun standardSearchAcceptsCaseInsensitiveHeader() {
        val search = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nst: ssdp:all\r\n\r\n"
        assertEquals("ssdp:all", server.extractSearchTarget(search))
    }

    @Test
    fun ignoresMissingOrEmptyTargetAndBody() {
        assertNull(server.extractSearchTarget("M-SEARCH * HTTP/1.1\n\nST: ssdp:all"))
        assertNull(server.extractSearchTarget("M-SEARCH * HTTP/1.1\nST:  \n\n"))
    }
}
