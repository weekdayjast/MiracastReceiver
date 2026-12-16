package top.jast.miracastreceiver.castplus

/**
 * Back-key policy for Cast+ playback.
 *
 * A single Back press is forwarded to the Cast+ source. A second press within
 * [windowMs] of the first exits the local Cast+ session without forwarding.
 * If forwarding fails (for example the source does not accept remote keys),
 * the session exits locally so the user is never left stuck.
 */
internal class CastPlusBackPolicy(private val windowMs: Long = 1_000L) {
    private var lastForwardedAt: Long? = null

    /** @return true when the local Cast+ session should exit. */
    fun onBack(now: Long, forwardToSource: () -> Boolean): Boolean {
        val last = lastForwardedAt
        if (last != null && now - last in 0..windowMs) {
            lastForwardedAt = null
            return true
        }
        return if (forwardToSource()) {
            lastForwardedAt = now
            false
        } else {
            lastForwardedAt = null
            true
        }
    }
}
