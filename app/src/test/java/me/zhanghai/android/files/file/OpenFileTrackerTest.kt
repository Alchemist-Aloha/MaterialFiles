/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenFileTrackerTest {
    private var canStart = true
    private var startCount = 0
    private var stopCount = 0
    private var isLocked = false
    private var idleCheckMillis: Long? = null
    private var now = 0L

    private val tracker = OpenFileTracker(
        startService = { canStart.also { if (it) ++startCount } },
        stopService = { ++stopCount },
        setLocked = { isLocked = it },
        scheduleIdleCheck = { idleCheckMillis = now + it },
        currentTimeMillis = { now }
    )

    private fun read() {
        if (tracker.shouldNotifyRead()) {
            tracker.onFileRead()
        }
    }

    private fun runIdleCheck() {
        now = idleCheckMillis!!
        idleCheckMillis = null
        tracker.onIdleCheck()
    }

    @Test
    fun retriesStartingServiceThatWasRefused() {
        canStart = false
        tracker.onFileOpened()
        assertEquals(0, startCount)
        canStart = true
        // Reading is enough, without having to close or open any file.
        read()
        assertEquals(1, startCount)
        tracker.onFileOpened()
        assertEquals(1, startCount)
        tracker.onFileReleased()
        assertEquals(0, stopCount)
        tracker.onFileReleased()
        assertEquals(1, stopCount)
    }

    @Test
    fun holdsLocksOnlyWhileReading() {
        tracker.onFileOpened()
        assertFalse(isLocked)
        read()
        assertTrue(isLocked)
        now += 50_000
        read()
        runIdleCheck()
        assertTrue(isLocked)
        // The player is paused now.
        runIdleCheck()
        assertEquals(110_000L, now)
        assertFalse(isLocked)
        read()
        assertTrue(isLocked)
        tracker.onFileReleased()
        assertFalse(isLocked)
    }

    @Test
    fun lateReadAfterReleaseDoesNotLock() {
        tracker.onFileOpened()
        tracker.onFileReleased()
        read()
        assertFalse(isLocked)
        assertEquals(1, startCount)
    }
}
