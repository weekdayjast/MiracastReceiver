package top.jast.miracastreceiver.castplus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastPlusBackPolicyTest {
    private class Forwarder {
        var calls = 0
        fun forward(result: Boolean = true): Boolean {
            calls++
            return result
        }
    }

    @Test
    fun singleBackIsForwardedToSource() {
        val policy = CastPlusBackPolicy()
        val forwarder = Forwarder()

        assertFalse(policy.onBack(1_000L) { forwarder.forward() })
        assertEquals(1, forwarder.calls)
    }

    @Test
    fun secondBackWithinOneSecondExitsWithoutForwarding() {
        val policy = CastPlusBackPolicy()
        val forwarder = Forwarder()

        assertFalse(policy.onBack(1_000L) { forwarder.forward() })
        assertTrue(policy.onBack(1_500L) { forwarder.forward() })
        assertEquals("the second Back must be handled locally", 1, forwarder.calls)
    }

    @Test
    fun secondBackExactlyAtTheWindowBoundaryExits() {
        val policy = CastPlusBackPolicy()
        val forwarder = Forwarder()

        assertFalse(policy.onBack(1_000L) { forwarder.forward() })
        assertTrue(policy.onBack(2_000L) { forwarder.forward() })
        assertEquals(1, forwarder.calls)
    }

    @Test
    fun secondBackAfterTheWindowIsForwardedAgain() {
        val policy = CastPlusBackPolicy()
        val forwarder = Forwarder()

        assertFalse(policy.onBack(1_000L) { forwarder.forward() })
        assertFalse(policy.onBack(2_001L) { forwarder.forward() })
        assertEquals(2, forwarder.calls)
    }

    @Test
    fun forwardFailureFallsBackToLocalExit() {
        val policy = CastPlusBackPolicy()
        val forwarder = Forwarder()

        assertTrue(policy.onBack(1_000L) { forwarder.forward(result = false) })
        assertEquals(1, forwarder.calls)
    }

    @Test
    fun afterForwardFailureTheNextBackIsForwardedAgain() {
        val policy = CastPlusBackPolicy()
        val forwarder = Forwarder()

        assertTrue(policy.onBack(1_000L) { forwarder.forward(result = false) })
        assertFalse(policy.onBack(1_100L) { forwarder.forward() })
        assertEquals(2, forwarder.calls)
    }
}
