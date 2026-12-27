package com.powerplayer.app.player

/**
 * Tells a tap on a volume key from a hold. A tap changes the volume (when the key is released);
 * holding for [HOLD_MS] changes the song once, and leaves the volume alone.
 *
 * Directions are +1 (volume up) and -1 (volume down). [schedule] runs a block after a delay and
 * returns a function that cancels it; [now] is a millisecond clock.
 */
class VolumeKeyHold(
    private val schedule: (delayMs: Long, block: () -> Unit) -> (() -> Unit),
    private val now: () -> Long,
    private val onTap: (direction: Int) -> Unit,
    private val onHold: (direction: Int) -> Unit,
) {
    private var direction = 0
    private var held = false
    private var lastEvent = 0L
    private var cancelTimer: (() -> Unit)? = null

    val isPressed get() = direction != 0

    /** Key went down. Repeats of the same key while it is held are ignored. */
    fun press(dir: Int) {
        val time = now()
        // If a release got lost after a hold, don't ignore the next press forever.
        val stale = held && time - lastEvent > 1_000
        lastEvent = time
        if (dir == direction && !stale) return
        cancelTimer?.invoke()
        direction = dir
        held = false
        cancelTimer = schedule(HOLD_MS) {
            held = true
            lastEvent = now()
            onHold(dir)
        }
    }

    fun release() {
        cancelTimer?.invoke()
        cancelTimer = null
        val dir = direction
        val wasHeld = held
        direction = 0
        held = false
        if (dir != 0 && !wasHeld) onTap(dir)
    }

    /** Forgets the current press without a tap or a hold. */
    fun cancel() {
        cancelTimer?.invoke()
        cancelTimer = null
        direction = 0
        held = false
    }

    companion object {
        const val HOLD_MS = 500L
    }
}
