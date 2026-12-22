/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

/**
 * Decides when [OpenFileService] should run and hold its locks. The locks are only held while files
 * are actually being read, because a paused player can keep its file open for hours.
 *
 * Every method except [shouldNotifyRead] must be called on the same thread.
 */
internal class OpenFileTracker(
    private val startService: () -> Boolean,
    private val stopService: () -> Unit,
    private val setLocked: (Boolean) -> Unit,
    private val scheduleIdleCheck: (Long) -> Unit,
    private val currentTimeMillis: () -> Long
) {
    var openCount = 0
        private set
    private var isServiceStarted = false
    @Volatile
    private var isActive = false
    @Volatile
    private var lastReadMillis = 0L

    fun onFileOpened() {
        ++openCount
        ensureServiceStarted()
    }

    fun onFileReleased() {
        if (openCount == 0) {
            return
        }
        --openCount
        if (openCount == 0) {
            if (isServiceStarted) {
                isServiceStarted = false
                stopService()
            }
            setActive(false)
        }
    }

    /** Records a read from any thread, and returns whether [onFileRead] needs to be called. */
    fun shouldNotifyRead(): Boolean {
        lastReadMillis = currentTimeMillis()
        return !isActive
    }

    fun onFileRead() {
        if (openCount == 0 || isActive) {
            return
        }
        ensureServiceStarted()
        setActive(true)
        scheduleIdleCheck(IDLE_MILLIS)
    }

    fun onIdleCheck() {
        if (!isActive) {
            return
        }
        val remainingMillis = lastReadMillis + IDLE_MILLIS - currentTimeMillis()
        if (remainingMillis > 0) {
            scheduleIdleCheck(remainingMillis)
        } else {
            setActive(false)
        }
    }

    // The system may refuse to start a foreground service now but allow it later.
    private fun ensureServiceStarted() {
        if (!isServiceStarted) {
            isServiceStarted = startService()
        }
    }

    private fun setActive(active: Boolean) {
        if (isActive != active) {
            isActive = active
            setLocked(active)
        }
    }

    companion object {
        // Players typically buffer for less than this before reading again.
        const val IDLE_MILLIS = 60_000L
    }
}
