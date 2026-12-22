/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SequentialEntryReaderTest {
    private val names = List(100) { "entry$it" }

    private val archives = mutableListOf<FakeArchive>()

    private inner class FakeArchive : SequentialEntryReader.OpenArchive {
        var index = -1
        val closed = CountDownLatch(1)

        override fun nextEntryName(): String? {
            check(closed.count == 1L)
            return names.getOrNull(++index)
        }

        override fun newDataInputStream(): InputStream {
            val content = names[index].byteInputStream()
            return object : InputStream() {
                override fun read(): Int {
                    check(closed.count == 1L)
                    return content.read()
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (names[index] == "entry50") {
                        throw IOException("Broken entry")
                    }
                    return content.read(b, off, len)
                }
            }
        }

        override fun close() {
            check(closed.count == 1L) { "Closed twice" }
            closed.countDown()
        }
    }

    private fun newReader(idleTimeoutMillis: Long = 60_000) =
        SequentialEntryReader(idleTimeoutMillis) { FakeArchive().also { archives += it } }

    private fun SequentialEntryReader.open(index: Int, passwords: List<String> = emptyList()) =
        newInputStream(index, names[index], passwords)!!

    private fun SequentialEntryReader.assertReads(index: Int, passwords: List<String> = emptyList()) {
        val content = open(index, passwords).use { String(it.readBytes()) }
        assertEquals(names[index], content)
    }

    private val openCount: Int
        get() = archives.count { it.closed.count == 1L }

    @Test
    fun readsEntriesInOrderWithOneArchive() {
        val reader = newReader()
        for (index in names.indices.filter { it % 3 == 0 && it != 50 }) {
            reader.assertReads(index)
        }
        assertEquals(1, archives.size)
    }

    @Test
    fun startsOverForAnEarlierEntryOrAnotherPassword() {
        val reader = newReader()
        reader.assertReads(10)
        reader.assertReads(10)
        reader.assertReads(3)
        reader.assertReads(4, listOf("password"))
        assertEquals(4, archives.size)
        assertEquals(1, openCount)
    }

    @Test
    fun readsConcurrentEntriesWithSeparateArchives() {
        val reader = newReader()
        val first = reader.open(1)
        val second = reader.open(2)
        assertEquals("entry1", String(first.readBytes()))
        assertEquals("entry2", String(second.readBytes()))
        first.close()
        first.close()
        second.close()
        assertThrows(IOException::class.java) { first.read() }
        assertEquals(1, openCount)
    }

    @Test
    fun doesNotContinueAfterAFailedRead() {
        val reader = newReader()
        assertThrows(IOException::class.java) { reader.open(50).use { it.readBytes() } }
        assertEquals(0, openCount)
        reader.assertReads(51)
    }

    @Test
    fun resetClosesTheArchiveEvenIfItIsStillBeingRead() {
        val reader = newReader()
        reader.assertReads(1)
        reader.reset()
        assertEquals(0, openCount)
        val inputStream = reader.open(2)
        reader.reset()
        assertEquals(1, openCount)
        inputStream.close()
        assertEquals(0, openCount)
    }

    @Test
    fun closesTheArchiveWhenIdleOrWithoutTheEntry() {
        val reader = newReader(10)
        reader.assertReads(1)
        assertTrue(archives.single().closed.await(10, TimeUnit.SECONDS))
        assertNull(reader.newInputStream(5, "missing", emptyList()))
        assertEquals(0, openCount)
    }
}
