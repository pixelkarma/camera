package com.pixelkarma.camera

/** Bounds the number of taps, camera requests, and JPEGs waiting to be saved. */
internal class RegularPhotoBacklog(private val capacity: Int = 6) {
    private val waiting = ArrayDeque<Int>()
    private var saving = 0

    fun offer(orientation: Int, capturing: Boolean): Boolean {
        if (waiting.size + saving + (if (capturing) 1 else 0) >= capacity) return false
        waiting.addLast(orientation)
        return true
    }

    fun next(): Int? = waiting.removeFirstOrNull()

    fun canCapture(): Boolean = saving < capacity

    fun savingStarted() { saving++ }

    fun savingFinished() { saving-- }

    fun clearWaiting() { waiting.clear() }
}
