package io.github.jqssun.airplay.renderer

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class MirrorOutputDrainTest {
    @Test fun delayedFirstFrameIsDisplayedWithoutAnotherInputPacket() {
        val lock = Object()
        var current = true
        var outputReady = false
        val initialPoll = CountDownLatch(1)
        val displayed = CountDownLatch(1)
        val errors = mutableListOf<Exception>()
        val worker = MirrorOutputDrain(lock, { current }, {
            initialPoll.countDown()
            if (outputReady) displayed.countDown()
        }, { errors.add(it) })
        worker.start()
        try {
            assertTrue(initialPoll.await(2, TimeUnit.SECONDS))
            // The decoder finishes after feedFrame's first dequeue returned empty.
            // No further feedFrame call is made to trigger another dequeue.
            synchronized(lock) { outputReady = true }
            assertTrue(displayed.await(2, TimeUnit.SECONDS))
        } finally {
            synchronized(lock) { current = false; lock.notifyAll() }
            worker.join(2000)
        }
        assertFalse(worker.isAlive)
        assertTrue(errors.isEmpty())
    }

    @Test fun releasedDecoderIsNeverPolledAgain() {
        val lock = Object()
        var current = true
        var polls = 0
        val polled = CountDownLatch(1)
        val worker = MirrorOutputDrain(lock, { current }, {
            polls++
            polled.countDown()
        }, { throw AssertionError(it) })
        worker.start()
        assertTrue(polled.await(2, TimeUnit.SECONDS))
        val beforeRelease = synchronized(lock) {
            current = false
            lock.notifyAll()
            polls
        }
        worker.join(2000)
        assertFalse(worker.isAlive)
        assertEquals(beforeRelease, polls)
    }

    @Test fun decoderFailureStopsWorkerAndResetsOnce() {
        val lock = Object()
        val failure = IllegalStateException("decoder released")
        val errors = mutableListOf<Exception>()
        val worker = MirrorOutputDrain(lock, { true }, { throw failure }, { errors.add(it) })
        worker.start()
        worker.join(2000)
        assertFalse(worker.isAlive)
        assertEquals(listOf(failure), errors)
    }
}
