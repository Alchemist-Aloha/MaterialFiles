/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.DirectoryIteratorException
import java8.nio.file.DirectoryStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class DirectoryLoaderTest {
    private class FakeDirectory(private val names: Sequence<String>) : DirectoryStream<String> {
        var isClosed = false
        var closeFailure: IOException? = null

        override fun iterator(): MutableIterator<String> {
            val iterator = names.iterator()
            return object : MutableIterator<String>, Iterator<String> by iterator {
                override fun remove() = throw UnsupportedOperationException()
            }
        }

        override fun close() {
            isClosed = true
            closeFailure?.let { throw it }
        }
    }

    private val names = List(40) { "$it" }

    @Test
    fun loadsItemsConcurrentlyAndSkipsFailedOnes() {
        val directory = FakeDirectory(names.asSequence())
        // Only passes if 4 items are being loaded at the same time.
        val barrier = CyclicBarrier(4)
        var loaded: List<String>? = null
        loadDirectory(directory, 4, {
            barrier.await(10, TimeUnit.SECONDS)
            if (it == "7") throw IOException("Expected by test") else it
        }, {}) {
            assertFalse("Should not wait for closing", directory.isClosed)
            loaded = it
        }
        assertEquals((names - "7").toSet(), loaded!!.toSet())
        assertEquals(39, loaded!!.size)
        assertTrue(directory.isClosed)
    }

    @Test
    fun reportsProgressBeforeSlowItemsAreLoaded() {
        for (parallelism in listOf(1, 2)) {
            val progresses = mutableListOf<List<String>>()
            var loaded: List<String>? = null
            loadDirectory(FakeDirectory(names.take(10).asSequence()), parallelism, {
                Thread.sleep(60)
                it
            }, { progresses += it }) { loaded = it }
            assertTrue(progresses.isNotEmpty())
            assertTrue(progresses.first().size in 1..9)
            assertEquals(names.take(10).toSet(), loaded!!.toSet())
        }
    }

    @Test
    fun closeFailureDoesNotFailLoadedDirectory() {
        val directory = FakeDirectory(names.asSequence())
        directory.closeFailure = IOException("Expected by test")
        var loadedCount = 0
        loadDirectory(directory, 1, { it }, {}) { loadedCount = it.size }
        assertEquals(40, loadedCount)
    }

    @Test
    fun iterationFailureIsThrownAndClosesDirectory() {
        val directory = FakeDirectory(
            sequence {
                yield("a")
                throw DirectoryIteratorException(IOException("Expected by test"))
            }
        )
        assertThrows(DirectoryIteratorException::class.java) {
            loadDirectory(directory, 2, { it }, {}) { throw AssertionError() }
        }
        assertTrue(directory.isClosed)
    }

    @Test
    fun interruptionStopsLoadingRemainingItems() {
        val directory = FakeDirectory(names.asSequence())
        val started = CountDownLatch(2)
        val finish = CountDownLatch(1)
        val loadCount = AtomicInteger()
        var isLoaded = false
        var exception: Exception? = null
        val thread = thread {
            try {
                loadDirectory(directory, 2, {
                    loadCount.incrementAndGet()
                    started.countDown()
                    finish.await()
                    it
                }, {}) { isLoaded = true }
            } catch (e: Exception) {
                exception = e
            }
        }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        thread.interrupt()
        thread.join(10_000)
        finish.countDown()
        assertFalse(thread.isAlive)
        assertTrue(exception is InterruptedException)
        assertFalse(isLoaded)
        assertTrue(directory.isClosed)
        Thread.sleep(100)
        assertEquals(2, loadCount.get())
    }
}
