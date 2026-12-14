package top.jast.miracastreceiver.service

import top.jast.miracastreceiver.service.PlaybackSessionManager.Source

/** Main-thread audio focus policy. Cast+ manages focus inside Huawei's SDK. */
internal class PlaybackFocusController(
    private val request: (() -> Unit) -> Boolean,
    private val abandon: () -> Unit,
    private val onLost: () -> Unit
) {
    private var generation = 0L
    private var requested = false
    private var held = false

    fun acquire(source: Source): Boolean {
        if (source == Source.CAST_PLUS) {
            // The SDK requests AUDIOFOCUS_GAIN_TRANSIENT when its audio decoder starts.
            // A second app-owned request would treat that handoff as session loss.
            release()
            return true
        }
        if (held) return true
        val current = ++generation
        requested = true
        val granted = request {
            if (requested && generation == current) onLost()
        }
        if (generation != current) return false
        held = granted
        return granted
    }

    fun release() {
        // Invalidate queued callbacks before abandoning the platform request.
        generation++
        val needsRelease = requested
        requested = false
        held = false
        if (needsRelease) abandon()
    }
}
