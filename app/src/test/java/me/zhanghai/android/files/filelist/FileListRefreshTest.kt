/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */
package me.zhanghai.android.files.filelist

import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.FileTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileListRefreshTest {
    private val detector = DirectoryChangeDetector()

    private fun check(seconds: Long) = detector.onChecked(FileTime.fromMillis(seconds * 1000))

    @Test
    fun loadsOnceMoreAfterAChangeSettled() {
        assertFalse(check(1))
        assertFalse(check(1))
        assertTrue(check(2))
        detector.onLoad()
        assertFalse(check(2))
        // Another file may have been deleted within the same second, after the load.
        assertTrue(check(2))
        detector.onLoad()
        assertFalse(check(2))
        assertFalse(check(2))
    }

    @Test
    fun ignoresTheTimeChangedByWhatWasLoaded() {
        assertFalse(check(1))
        detector.onLoad()
        assertFalse(check(2))
        assertFalse(check(2))
    }

    @Test
    fun dropsOnlyFilesThatNoLongerExist() {
        val files = List(20) { "$it" }
        val reloaded = reloadExisting(files, 4) {
            when (it) {
                "3" -> throw NoSuchFileException(it)
                "5" -> throw IOException("Expected by test")
                else -> it + "new"
            }
        }
        assertEquals((files - "3").map { if (it == "5") it else it + "new" }, reloaded)
    }
}
