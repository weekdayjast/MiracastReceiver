package top.jast.miracastreceiver.miracast

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Wire-level checks for UIBC HIDC: connect failure, touch absolute descriptor,
 * and switching back to the relative mouse descriptor before mouse reports.
 */
class UibcSenderTest {
    private val resources = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        resources.asReversed().forEach { runCatching { it.close() } }
        resources.clear()
    }

    private data class Frame(
        val hidType: Int,
        val usage: Int,
        val value: ByteArray,
    )

    private fun readFrame(input: DataInputStream): Frame {
        val header = ByteArray(4)
        input.readFully(header)
        val type = header[1].toInt() and 0xff
        val total = ((header[2].toInt() and 0xff) shl 8) or (header[3].toInt() and 0xff)
        // The UIBC length covers the 4-byte header plus the HIDC body.
        val payload = ByteArray(total - 4)
        input.readFully(payload)
        assertEquals("only HIDC frames are expected", 1, type)
        val hidType = payload[1].toInt() and 0xff
        val usage = payload[2].toInt() and 0xff
        val valueLength = ((payload[3].toInt() and 0xff) shl 8) or (payload[4].toInt() and 0xff)
        assertEquals("HIDC value length must match the payload", payload.size - 5, valueLength)
        return Frame(hidType, usage, payload.copyOfRange(5, payload.size))
    }

    @Test
    fun descriptorRequestDoesNotWaitForNextHeader() {
        checkDescriptorReplies(1)
    }

    @Test
    fun consecutiveDescriptorRequestsStayAligned() {
        checkDescriptorReplies(2)
    }

    private fun checkDescriptorReplies(count: Int) {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        resources += server
        val sender = UibcSender("127.0.0.1", server.localPort)
        resources += AutoCloseable { sender.close() }
        assertTrue(sender.connect())
        val socket = server.accept()
        resources += socket
        socket.soTimeout = 3_000
        val input = DataInputStream(socket.getInputStream())
        readFrame(input) // initial keyboard descriptor
        val mouse = readFrame(input)

        // 4-byte UIBC header followed by a 5-byte USB mouse descriptor request.
        val request = byteArrayOf(0, 1, 0, 9, 1, 1, 2, 0, 0)
        val output = socket.getOutputStream()
        repeat(count) { output.write(request) }
        output.flush()
        repeat(count) {
            val reply = readFrame(input)
            assertEquals(1, reply.hidType)
            assertEquals(1, reply.usage)
            assertTrue(mouse.value.contentEquals(reply.value))
        }
    }

    @Test
    fun connectToClosedPortReturnsFalse() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        server.close()
        val sender = UibcSender("127.0.0.1", port)
        resources += AutoCloseable { sender.close() }

        assertFalse(sender.connect())
        assertFalse(sender.connected)
    }

    @Test
    fun touchThenMouseSwitchesDescriptorAndReportLengths() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        resources += server
        val sender = UibcSender("127.0.0.1", server.localPort)
        resources += AutoCloseable { sender.close() }

        var accepted: Socket? = null
        val acceptThread = Thread { accepted = server.accept() }.apply {
            isDaemon = true
            start()
        }
        assertTrue(sender.connect())
        acceptThread.join(3_000)
        val socket = requireNotNull(accepted)
        socket.soTimeout = 3_000
        resources += socket
        val input = DataInputStream(socket.getInputStream())

        // connect() sends the keyboard descriptor then the relative mouse descriptor.
        val keyboard = readFrame(input)
        val mouseRelative = readFrame(input)
        assertEquals(0, keyboard.hidType)
        assertEquals(1, keyboard.usage)
        assertEquals(1, mouseRelative.hidType)
        assertEquals(1, mouseRelative.usage)
        assertTrue("relative descriptor must be at least the boot mouse size", mouseRelative.value.size > 4)

        // First touch: absolute descriptor + 6-byte absolute report.
        sender.sendTouch(10_000, 20_000, true)
        val absoluteDescriptor = readFrame(input)
        val absoluteReport = readFrame(input)
        assertEquals(1, absoluteDescriptor.hidType)
        assertEquals(1, absoluteDescriptor.usage)
        assertFalse(
            "touch must switch to a different descriptor than the relative mouse",
            mouseRelative.value.contentEquals(absoluteDescriptor.value),
        )
        assertEquals(0, absoluteReport.usage)
        assertEquals("absolute touch report is 6 bytes", 6, absoluteReport.value.size)

        // Mouse after touch: the relative descriptor must be restored before the 4-byte report.
        sender.sendMouse(5, -3)
        val restoredDescriptor = readFrame(input)
        val relativeReport = readFrame(input)
        assertEquals(1, restoredDescriptor.hidType)
        assertEquals(1, restoredDescriptor.usage)
        assertTrue(
            "mouse after touch must restore the relative descriptor",
            mouseRelative.value.contentEquals(restoredDescriptor.value),
        )
        assertEquals(0, relativeReport.usage)
        assertEquals("relative mouse report is 4 bytes", 4, relativeReport.value.size)
    }

    @Test
    fun touchThenMouseButtonSwitchesDescriptorAndReportsInOrder() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        resources += server
        val sender = UibcSender("127.0.0.1", server.localPort)
        resources += AutoCloseable { sender.close() }

        var accepted: Socket? = null
        val acceptThread = Thread { accepted = server.accept() }.apply {
            isDaemon = true
            start()
        }
        assertTrue(sender.connect())
        acceptThread.join(3_000)
        val socket = requireNotNull(accepted)
        socket.soTimeout = 3_000
        resources += socket
        val input = DataInputStream(socket.getInputStream())

        readFrame(input) // keyboard descriptor
        val mouseRelative = readFrame(input)

        sender.sendTouch(10_000, 20_000, true)
        readFrame(input) // absolute descriptor
        assertEquals(6, readFrame(input).value.size)

        // No pointer move: press and release a mouse button directly after touch.
        // The descriptor switch and both reports must arrive in the same order.
        sender.sendMouseButton(android.view.MotionEvent.BUTTON_PRIMARY, true)
        sender.sendMouseButton(android.view.MotionEvent.BUTTON_PRIMARY, false)
        val restored = readFrame(input)
        assertTrue(
            "button after touch must restore the relative descriptor",
            mouseRelative.value.contentEquals(restored.value),
        )
        val down = readFrame(input)
        val up = readFrame(input)
        assertEquals(0, down.usage)
        assertEquals(4, down.value.size)
        assertEquals(1, down.value[0].toInt() and 0xff)
        assertEquals(0, up.value[0].toInt() and 0xff)
    }
}
