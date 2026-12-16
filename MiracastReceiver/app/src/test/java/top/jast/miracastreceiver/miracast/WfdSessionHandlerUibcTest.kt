package top.jast.miracastreceiver.miracast

import android.content.ContextWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Exercises the RTSP M4 UIBC enable/disable state machine on a real loopback
 * socket pair, without Android framework services.
 */
class WfdSessionHandlerUibcTest {
    private val resources = mutableListOf<AutoCloseable>()

    @Before
    fun resetBridge() {
        UibcBridge.sender = null
    }

    @After
    fun tearDown() {
        UibcBridge.sender = null
        resources.asReversed().forEach { runCatching { it.close() } }
        resources.clear()
    }

    private fun <T : AutoCloseable> track(resource: T): T {
        resources += resource
        return resource
    }

    private class Fixture(
        val handler: WfdSessionHandler,
        val thread: Thread,
        val source: Socket,
        val sourceOut: OutputStream,
        val sourceIn: InputStream,
    ) : AutoCloseable {
        override fun close() {
            runCatching { source.close() }
            thread.join(3_000)
        }
    }

    private fun startHandler(uibcEnabled: Boolean): Fixture {
        val server = track(ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        val sink = track(Socket())
        sink.connect(InetSocketAddress("127.0.0.1", server.localPort), 2_000)
        val source = track(server.accept())
        source.soTimeout = 8_000
        val handler = WfdSessionHandler(
            context = ContextWrapper(null),
            socket = sink,
            rtpPort = 19_000,
            uibcEnabled = uibcEnabled,
            customModeProvider = { null },
        )
        val thread = Thread { handler.handleSession() }.apply {
            isDaemon = true
            start()
        }
        return Fixture(handler, thread, source, source.getOutputStream(), source.getInputStream())
    }

    private fun sendSetParameter(fixture: Fixture, cseq: Int, body: String) {
        val payload = body.toByteArray(Charsets.UTF_8)
        val request = "SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0\r\n" +
            "CSeq: $cseq\r\n" +
            "Content-Type: text/parameters\r\n" +
            "Content-Length: ${payload.size}\r\n\r\n" + body
        fixture.sourceOut.write(request.toByteArray(Charsets.UTF_8))
        fixture.sourceOut.flush()
    }

    private fun readResponse(fixture: Fixture): String {
        val header = StringBuilder()
        while (!header.endsWith("\r\n\r\n")) {
            val b = fixture.sourceIn.read()
            if (b < 0) break
            header.append(b.toChar())
        }
        return header.toString()
    }

    private fun uibcBody(port: Int, setting: String): String =
        "wfd_uibc_capability: input_category_list=GENERIC,HIDC;" +
            "generic_cap_list=Mouse,SingleTouch;" +
            "hidc_cap_list=Keyboard/USB,Mouse/USB;port=$port\r\n" +
            "wfd_uibc_setting: $setting\r\n"

    private fun await(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    private fun readToEof(socket: Socket): Boolean {
        socket.soTimeout = 3_000
        val buffer = ByteArray(4096)
        while (true) {
            val n = try {
                socket.getInputStream().read(buffer)
            } catch (_: SocketTimeoutException) {
                return false
            }
            if (n < 0) return true
        }
    }

    @Test
    fun disableClosesActiveUibcSenderAndClearsBridge() {
        val uibcServer = track(ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        uibcServer.soTimeout = 3_000
        val fixture = startHandler(uibcEnabled = true)
        try {
            sendSetParameter(fixture, 1, uibcBody(uibcServer.localPort, "enable"))
            assertTrue(readResponse(fixture).contains("200 OK"))
            val uibcSocket = track(uibcServer.accept())
            await { UibcBridge.sender != null }
            assertNotNull("M4 enable should connect to the source UIBC port", UibcBridge.sender)

            sendSetParameter(fixture, 2, uibcBody(uibcServer.localPort, "disable"))
            assertTrue(readResponse(fixture).contains("200 OK"))
            await { UibcBridge.sender == null }
            assertNull("M4 disable must clear the published sender", UibcBridge.sender)
            assertTrue("M4 disable must close the UIBC TCP connection", readToEof(uibcSocket))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun enableWithoutSourcePortDoesNotConnectOrPublishSender() {
        val uibcServer = track(ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        uibcServer.soTimeout = 500
        val fixture = startHandler(uibcEnabled = true)
        try {
            sendSetParameter(fixture, 1, "wfd_uibc_setting: enable\r\n")
            assertTrue(readResponse(fixture).contains("200 OK"))
            try {
                uibcServer.accept()
                throw AssertionError("must not connect without a source UIBC port")
            } catch (_: SocketTimeoutException) {
                // expected
            }
            assertNull(UibcBridge.sender)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun uibcDisabledIgnoresEnableEvenWithSourcePort() {
        val uibcServer = track(ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        uibcServer.soTimeout = 500
        val fixture = startHandler(uibcEnabled = false)
        try {
            sendSetParameter(fixture, 1, uibcBody(uibcServer.localPort, "enable"))
            assertTrue(readResponse(fixture).contains("200 OK"))
            try {
                uibcServer.accept()
                throw AssertionError("UIBC disabled must not connect")
            } catch (_: SocketTimeoutException) {
                // expected
            }
            assertNull(UibcBridge.sender)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun enableToClosedPortFailsWithoutPublishingSender() {
        val closedServer = track(ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        val closedPort = closedServer.localPort
        closedServer.close()
        val fixture = startHandler(uibcEnabled = true)
        try {
            sendSetParameter(fixture, 1, uibcBody(closedPort, "enable"))
            assertTrue(readResponse(fixture).contains("200 OK"))
            Thread.sleep(300)
            assertNull("failed UIBC connect must not publish a sender", UibcBridge.sender)

            // The RTSP handler must remain alive after a failed UIBC connection.
            sendSetParameter(fixture, 2, "wfd_uibc_setting: disable\r\n")
            assertTrue(readResponse(fixture).contains("200 OK"))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun sessionCloseClearsActiveUibcSender() {
        val uibcServer = track(ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        uibcServer.soTimeout = 3_000
        val fixture = startHandler(uibcEnabled = true)
        try {
            sendSetParameter(fixture, 1, uibcBody(uibcServer.localPort, "enable"))
            assertTrue(readResponse(fixture).contains("200 OK"))
            val uibcSocket = track(uibcServer.accept())
            await { UibcBridge.sender != null }

            fixture.handler.close()
            await { UibcBridge.sender == null }
            assertNull(UibcBridge.sender)
            assertTrue(readToEof(uibcSocket))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun sourceClosedUibcAllowsEnableAgainOnSameRtspSession() {
        val uibcServer = track(ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")))
        uibcServer.soTimeout = 3_000
        val fixture = startHandler(uibcEnabled = true)
        try {
            sendSetParameter(fixture, 1, uibcBody(uibcServer.localPort, "enable"))
            assertTrue(readResponse(fixture).contains("200 OK"))
            val first = track(uibcServer.accept())
            await { UibcBridge.sender != null }

            // The source closes UIBC while the RTSP session stays open.
            first.close()
            await { UibcBridge.sender == null }
            assertNull("reader EOF must clear the bridge", UibcBridge.sender)

            sendSetParameter(fixture, 2, uibcBody(uibcServer.localPort, "enable"))
            assertTrue(readResponse(fixture).contains("200 OK"))
            val second = track(uibcServer.accept())
            await { UibcBridge.sender != null }
            assertNotNull("a second enable must reconnect UIBC", UibcBridge.sender)

            sendSetParameter(fixture, 3, uibcBody(uibcServer.localPort, "disable"))
            assertTrue(readResponse(fixture).contains("200 OK"))
            await { UibcBridge.sender == null }
            assertTrue(readToEof(second))
        } finally {
            fixture.close()
        }
    }
}
