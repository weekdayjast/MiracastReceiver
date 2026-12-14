package io.github.jqssun.airplay.renderer

/** Poll asynchronous decoder output even when the sender's screen stops changing. */
internal class MirrorOutputDrain(
    private val lock: Object,
    private val isCurrent: () -> Boolean,
    private val drain: () -> Unit,
    private val onError: (Exception) -> Unit,
) : Thread("AirPlayMirrorOutput") {
    init { isDaemon = true }

    override fun run() {
        while (true) {
            synchronized(lock) {
                // Checked under the codec owner's lock: no dequeue can race
                // with release or access a replacement session's decoder.
                if (!isCurrent()) return
                try {
                    drain()
                    lock.wait(5L)
                } catch (e: InterruptedException) {
                    interrupt()
                    return
                } catch (e: Exception) {
                    onError(e)
                    return
                }
            }
        }
    }
}
