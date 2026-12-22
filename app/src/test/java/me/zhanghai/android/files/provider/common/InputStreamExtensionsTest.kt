/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class InputStreamExtensionsTest {
    @After
    fun clearInterrupt() {
        Thread.interrupted()
    }

    @Test
    fun copiesBoundarySizesBeforeFinalProgress() {
        for (size in listOf(0, 1, COPY_BUFFER_SIZE - 1, COPY_BUFFER_SIZE, COPY_BUFFER_SIZE + 1)) {
            val data = ByteArray(size) { (it * 31).toByte() }
            val output = ByteArrayOutputStream()
            var reported = 0L
            data.inputStream().copyTo(output, 60_000L) { delta ->
                reported += delta
                assertEquals(output.size().toLong(), reported)
            }
            assertArrayEquals(data, output.toByteArray())
            assertEquals(size.toLong(), reported)
        }
    }

    @Test
    fun coalescesShortReadsIntoOneMegabyteWrites() {
        val data = ByteArray(2 * COPY_BUFFER_SIZE + 123) { (it * 17).toByte() }
        val input = object : ByteArrayInputStream(data) {
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, minOf(len, 8192))
        }
        val writeSizes = mutableListOf<Int>()
        val output = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                writeSizes += len
                super.write(b, off, len)
            }
        }
        input.copyTo(output, 0L, null)
        assertEquals(listOf(COPY_BUFFER_SIZE, COPY_BUFFER_SIZE, 123), writeSizes)
        assertArrayEquals(data, output.toByteArray())
    }

    @Test
    fun failedWriteDoesNotReportUnwrittenBytes() {
        val data = ByteArray(COPY_BUFFER_SIZE + 100)
        var reported = 0L
        val output = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (len < COPY_BUFFER_SIZE) {
                    throw IOException("disk full")
                }
                super.write(b, off, len)
            }
        }
        assertThrows(IOException::class.java) {
            data.inputStream().copyTo(output, 0L) { reported += it }
        }
        assertEquals(COPY_BUFFER_SIZE.toLong(), reported)
    }

    @Test
    fun stopsWhenInterrupted() {
        val data = ByteArray(1024)
        Thread.currentThread().interrupt()
        assertThrows(InterruptedIOException::class.java) {
            data.inputStream().copyTo(ByteArrayOutputStream(), 0L, null)
        }
    }
}
