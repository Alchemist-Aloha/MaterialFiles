/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.DirectoryIteratorException
import java8.nio.file.DirectoryStream
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Loads all the files in [directory] with up to [parallelism] concurrent calls to [loadItem], and passes
 * the files loaded so far to [onProgress] every now and then, until [onLoaded]. Closes [directory].
 *
 * The order of the files is unspecified, and files that failed to load are omitted.
 */
@Throws(IOException::class)
fun <P, T> loadDirectory(
    directory: DirectoryStream<P>,
    parallelism: Int,
    loadItem: (P) -> T,
    onProgress: (List<T>) -> Unit,
    onLoaded: (List<T>) -> Unit
) {
    val items = mutableListOf<T>()
    fun getItems(): List<T> = synchronized(items) { items.toList() }
    fun load(path: P) {
        val item = try {
            loadItem(path)
        } catch (e: DirectoryIteratorException) {
            // TODO: Ignoring such a file can be misleading and we need to support files without
            //  information.
            e.printStackTrace()
            return
        } catch (e: IOException) {
            e.printStackTrace()
            return
        }
        synchronized(items) { items += item }
    }

    var progressIntervalNanos = MIN_PROGRESS_INTERVAL_NANOS
    var nextProgressNanos = System.nanoTime() + progressIntervalNanos
    fun maybeReportProgress() {
        if (System.nanoTime() - nextProgressNanos < 0) {
            return
        }
        getItems().takeIf { it.isNotEmpty() }?.let(onProgress)
        // Displaying more files takes longer, so do it less often.
        progressIntervalNanos =
            (progressIntervalNanos * 2).coerceAtMost(MAX_PROGRESS_INTERVAL_NANOS)
        nextProgressNanos = System.nanoTime() + progressIntervalNanos
    }

    val executor = if (parallelism > 1) Executors.newFixedThreadPool(parallelism) else null
    val futures = mutableListOf<Future<*>>()
    try {
        for (path in directory) {
            if (executor != null) {
                futures += executor.submit { load(path) }
            } else {
                load(path)
            }
            maybeReportProgress()
        }
        for (future in futures) {
            while (true) {
                try {
                    future.get(
                        (nextProgressNanos - System.nanoTime()).coerceAtLeast(0),
                        TimeUnit.NANOSECONDS
                    )
                    break
                } catch (e: TimeoutException) {
                    maybeReportProgress()
                } catch (e: ExecutionException) {
                    throw e.cause!!
                }
            }
        }
        // Closing takes another round trip for remote directories, so don't wait for it.
        onLoaded(getItems())
    } finally {
        // Let the calls already running finish, because interrupting them may leak remote handles.
        futures.forEach { it.cancel(false) }
        executor?.shutdown()
        try {
            directory.close()
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }
}

private val MIN_PROGRESS_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(200)
private val MAX_PROGRESS_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(2)
