/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java.io.IOException
import java8.nio.file.DirectoryIteratorException
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryEntryIteratorTest {
    private class FakeDirectory(vararg batches: List<String>) : DirectoryBatchReader {
        private val remaining = ArrayDeque(batches.toList())
        var readCount = 0
        var closeCount = 0
        var readFailure: IOException? = null

        override fun readBatch(): List<DirectoryEntry>? {
            readCount++
            readFailure?.let { throw it }
            return remaining.removeFirstOrNull()?.map {
                DirectoryEntry(it, FileAttributes.Builder().withSize(it.length.toLong()).build())
            }
        }

        override fun close() {
            closeCount++
        }
    }

    private data class TestPath(override val remotePath: String) : Client.Path {
        override val authority: Authority = Authority("host", 22, "user")
        override fun resolve(other: String): Client.Path = TestPath("$remotePath/$other")
        override fun toString(): String = remotePath
    }

    private val root = TestPath("/home/user")

    @Test
    fun iteratesAcrossBatchesAndSkipsEmptyIntermediateBatches() {
        val cached = mutableMapOf<Client.Path, FileAttributes>()
        val directory = FakeDirectory(listOf("a", "b"), emptyList(), listOf("c"))
        val iterator = openDirectoryEntryIterator(root, { directory }) { path, attrs ->
            cached[path] = attrs
        }
        val names = iterator.use { it.asSequence().map { p -> p.remotePath }.toList() }
        assertEquals(listOf("/home/user/a", "/home/user/b", "/home/user/c"), names)
        assertEquals(3, cached.size)
        assertEquals(1, directory.closeCount)
    }

    @Test
    fun earlyCloseDoesNotReadRemainingBatches() {
        val directory = FakeDirectory(listOf("first"), listOf("second"))
        val iterator = openDirectoryEntryIterator(root, { directory }) { _, _ -> }
        iterator.use {
            assertTrue(it.hasNext())
            assertEquals("/home/user/first", it.next().remotePath)
        }
        assertFalse(iterator.hasNext())
        assertEquals(1, directory.readCount)
        assertEquals(1, directory.closeCount)
    }

    @Test
    fun wrapsLaterBatchFailureInDirectoryIteratorException() {
        val directory = FakeDirectory(listOf("a"))
        val iterator = openDirectoryEntryIterator(root, { directory }) { _, _ -> }
        assertEquals("/home/user/a", iterator.next().remotePath)
        directory.readFailure = SFTPException(Response.StatusCode.PERMISSION_DENIED, "denied")
        assertThrows(DirectoryIteratorException::class.java) {
            iterator.hasNext()
        }
        iterator.close()
        assertEquals(1, directory.closeCount)
    }

    @Test
    fun closesDirectoryWhenFirstBatchFails() {
        val directory = FakeDirectory().apply {
            readFailure = SFTPException(Response.StatusCode.NO_SUCH_FILE, "missing")
        }
        assertThrows(ClientException::class.java) {
            openDirectoryEntryIterator(root, { directory }) { _, _ -> }
        }
        assertEquals(1, directory.closeCount)
    }
}
