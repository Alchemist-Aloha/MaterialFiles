/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.DirectoryIteratorException
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object WalkFileTreeSearchable {
    /** For providers that can handle concurrent requests over one connection. */
    const val REMOTE_PARALLELISM = 8

    /**
     * @param parallelism The number of directories to list at the same time
     */
    @Throws(IOException::class)
    fun search(
        directory: Path,
        query: String,
        intervalMillis: Long,
        listener: (List<Path>) -> Unit,
        parallelism: Int = 1
    ) {
        val paths = mutableListOf<Path>()
        var lastProgressMillis = System.currentTimeMillis()
        // We cannot use Files.find() or Files.walk() because it cannot ignore exceptions.
        walkFileTree(directory, parallelism) { path ->
            val fileName = path.fileName
            if (fileName != null && fileName.toString().contains(query, true)) {
                paths.add(path)
            }
            if (paths.isNotEmpty()) {
                val currentTimeMillis = System.currentTimeMillis()
                if (currentTimeMillis >= lastProgressMillis + intervalMillis) {
                    listener(paths)
                    lastProgressMillis = currentTimeMillis
                    paths.clear()
                }
            }
        }
        if (paths.isNotEmpty()) {
            listener(paths)
        }
    }

    /**
     * Visits everything below [start] while following links and ignoring errors, with directories
     * closer to [start] first.
     */
    @Throws(IOException::class)
    private fun walkFileTree(start: Path, parallelism: Int, visit: (Path) -> Unit) {
        val startAttributes = try {
            start.readAttributes(BasicFileAttributes::class.java)
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            e.printStackTrace()
            return
        }
        if (!startAttributes.isDirectory) {
            return
        }
        val executor = Executors.newFixedThreadPool(parallelism)
        val completionService = ExecutorCompletionService<List<Entry>>(executor)
        val isStopped = AtomicBoolean()
        try {
            var pendingCount = 0
            fun list(directory: Directory) {
                completionService.submit { directory.list(isStopped) }
                ++pendingCount
            }
            list(Directory(start, startAttributes.fileKey(), null, false))
            while (pendingCount > 0) {
                val entries = completionService.take().get()
                --pendingCount
                for (entry in entries) {
                    visit(entry.path)
                    throwIfInterrupted()
                    entry.directory?.let { list(it) }
                }
            }
        } catch (e: InterruptedException) {
            throw InterruptedIOException().apply { initCause(e) }
        } catch (e: ExecutionException) {
            throw e.cause!!
        } finally {
            // Let the calls already running finish, because interrupting them may leak remote
            // handles.
            isStopped.set(true)
            executor.shutdown()
        }
    }

    private class Entry(val path: Path, val directory: Directory?)

    private class Directory(
        private val path: Path,
        private val fileKey: Any?,
        private val parent: Directory?,
        private val isBelowLink: Boolean
    ) {
        fun list(isStopped: AtomicBoolean): List<Entry> {
            val entries = mutableListOf<Entry>()
            if (isStopped.get()) {
                return entries
            }
            try {
                path.newDirectoryStream().use { directoryStream ->
                    for (path in directoryStream) {
                        if (isStopped.get()) {
                            break
                        }
                        entries += Entry(path, getChildDirectory(path))
                    }
                }
            } catch (e: DirectoryIteratorException) {
                e.printStackTrace()
            } catch (e: IOException) {
                e.printStackTrace()
            }
            return entries
        }

        private fun getChildDirectory(path: Path): Directory? {
            val isLink: Boolean
            val attributes = try {
                val attributes = path.readAttributes(
                    BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
                )
                isLink = attributes.isSymbolicLink
                if (isLink) path.readAttributes(BasicFileAttributes::class.java) else attributes
            } catch (e: IOException) {
                e.printStackTrace()
                return null
            }
            if (!attributes.isDirectory) {
                return null
            }
            val directory = Directory(path, attributes.fileKey(), this, isBelowLink || isLink)
            // There can only be a loop with a link.
            if (directory.isBelowLink
                && generateSequence(this) { it.parent }.any { it.isSameFile(directory) }) {
                return null
            }
            return directory
        }

        private fun isSameFile(other: Directory): Boolean =
            if (fileKey != null && other.fileKey != null) {
                fileKey == other.fileKey
            } else {
                try {
                    path.isSameFile(other.path)
                } catch (e: IOException) {
                    e.printStackTrace()
                    false
                }
            }
    }

    @Throws(InterruptedIOException::class)
    private fun throwIfInterrupted() {
        if (Thread.interrupted()) {
            throw InterruptedIOException()
        }
    }
}
