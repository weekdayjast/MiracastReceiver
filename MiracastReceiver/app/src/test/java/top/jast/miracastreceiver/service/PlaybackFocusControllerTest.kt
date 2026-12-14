package top.jast.miracastreceiver.service

import org.junit.Assert.*
import org.junit.Test
import top.jast.miracastreceiver.service.PlaybackSessionManager.Source

class PlaybackFocusControllerTest {
    private class Fixture {
        val manager = PlaybackSessionManager()
        val requests = mutableListOf<() -> Unit>()
        val stopped = mutableListOf<Source>()
        var platformListener: (() -> Unit)? = null
        var abandonCount = 0
        var grant = true
        val focus: PlaybackFocusController = PlaybackFocusController(
            request = { listener ->
                requests += listener
                platformListener = listener
                grant
            },
            abandon = { abandonCount++; platformListener = null },
            onLost = { manager.stop(); focusRelease() }
        )

        private fun focusRelease(): Unit = focus.release()

        fun begin(source: Source): PlaybackSessionManager.Session? {
            val session = manager.begin(source) { stopped += source }
            if (focus.acquire(source)) return session
            manager.end(session)
            focus.release()
            return null
        }

        // Huawei's decoder requests GAIN_TRANSIENT with its own listener. Android
        // delivers LOSS_TRANSIENT to the app's previous, independent focus owner.
        fun sdkStartsAudio() { platformListener?.invoke() }
    }

    @Test fun castPlusDecoderCanTakeFocusWithoutDisconnectingItsSession() {
        val fixture = Fixture()
        val castPlus = fixture.begin(Source.CAST_PLUS)
        var playerClosed = false
        fixture.manager.bind(castPlus!!) { playerClosed = true }

        fixture.sdkStartsAudio()

        assertEquals(castPlus, fixture.manager.active)
        assertTrue(fixture.requests.isEmpty())
        assertTrue(fixture.stopped.isEmpty())
        assertFalse(playerClosed)
    }

    @Test fun castPlusDoesNotDependOnAnAppFocusGrant() {
        val fixture = Fixture().apply { grant = false }
        assertNotNull(fixture.begin(Source.CAST_PLUS))
        assertTrue(fixture.requests.isEmpty())
    }

    @Test fun switchingToCastPlusReleasesAppFocusAndIgnoresItsQueuedLoss() {
        val fixture = Fixture()
        fixture.begin(Source.AIRPLAY)
        val queuedLoss = fixture.requests.single()
        val castPlus = fixture.begin(Source.CAST_PLUS)

        queuedLoss()
        fixture.sdkStartsAudio()

        assertEquals(1, fixture.abandonCount)
        assertEquals(listOf(Source.AIRPLAY), fixture.stopped)
        assertEquals(castPlus, fixture.manager.active)
    }

    @Test fun replacementStillStopsCastPlusAndAcquiresAppFocus() {
        val fixture = Fixture()
        val castPlus = fixture.begin(Source.CAST_PLUS)!!
        var playerClosed = false
        fixture.manager.bind(castPlus) { playerClosed = true }

        val dlna = fixture.begin(Source.DLNA)

        assertTrue(playerClosed)
        assertEquals(listOf(Source.CAST_PLUS), fixture.stopped)
        assertEquals(1, fixture.requests.size)
        assertEquals(dlna, fixture.manager.active)
    }

    @Test fun oldFocusCallbackCannotStopANewAppOwnedRequest() {
        val fixture = Fixture()
        fixture.begin(Source.MIRACAST)
        val oldLoss = fixture.requests.single()
        fixture.begin(Source.CAST_PLUS)
        val dlna = fixture.begin(Source.DLNA)

        oldLoss()
        assertEquals(dlna, fixture.manager.active)
        fixture.requests.last().invoke()
        assertNull(fixture.manager.active)
        assertEquals(listOf(Source.MIRACAST, Source.CAST_PLUS, Source.DLNA), fixture.stopped)
    }

    @Test fun currentAppFocusLossStillReleasesPictureAndTransportOnce() {
        val fixture = Fixture()
        val session = fixture.begin(Source.MIRACAST)!!
        var playerStops = 0
        fixture.manager.bind(session) { playerStops++ }
        val loss = fixture.requests.single()

        loss()
        loss()

        assertNull(fixture.manager.active)
        assertEquals(1, playerStops)
        assertEquals(listOf(Source.MIRACAST), fixture.stopped)
        assertEquals(1, fixture.abandonCount)
    }

    @Test fun deniedFocusStillRejectsAppManagedPlayback() {
        val fixture = Fixture().apply { grant = false }
        assertNull(fixture.begin(Source.DLNA))
        assertNull(fixture.manager.active)
        assertEquals(listOf(Source.DLNA), fixture.stopped)
        assertEquals(1, fixture.abandonCount)
    }
}
