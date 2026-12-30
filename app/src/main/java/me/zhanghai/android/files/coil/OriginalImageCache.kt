/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import java.io.IOException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.filelist.isRemotePath
import me.zhanghai.android.files.provider.archive.archiveSupportsRandomAccess
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.isEncrypted
import me.zhanghai.android.files.provider.common.newInputStream
import okio.buffer

/**
 * Keeps the images that are slow to read, i.e. those on a server or in an archive, as they are, so
 * that the image viewer reads them only once for preloading, viewing and zooming.
 */
@OptIn(ExperimentalCoilApi::class)
object OriginalImageCache {
    private const val MAX_SIZE_BYTES = 256L * 1024 * 1024
    private const val MAX_IMAGE_SIZE_BYTES = MAX_SIZE_BYTES / 4

    private val diskCache: DiskCache by lazy {
        DiskCache.Builder()
            .directory(application.cacheDir.resolve("images"))
            .maxSizeBytes(MAX_SIZE_BYTES)
            .build()
    }

    private val mutexes = Array(64) { Mutex() }

    /**
     * @return null if the image should be read directly instead. The snapshot must be closed after
     *         using its file.
     */
    suspend fun open(path: Path, attributes: BasicFileAttributes): DiskCache.Snapshot? {
        // Don't leave what's encrypted on the disk.
        if (!path.isRemotePath || attributes.isEncrypted()
            || attributes.size() > MAX_IMAGE_SIZE_BYTES) {
            return null
        }
        val key = getImageCacheKey(path, attributes)
        return mutexes[key.hashCode().mod(mutexes.size)].withLock {
            try {
                diskCache.openSnapshot(key) ?: path.withSequentialRead { write(key, path) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // May also be a full disk, so let the caller try to read it directly.
                e.printStackTrace()
                null
            }
        }
    }

    @Throws(IOException::class)
    private suspend fun write(key: String, path: Path): DiskCache.Snapshot? {
        val editor = diskCache.openEditor(key) ?: return null
        var successful = false
        try {
            path.newInputStream().use { inputStream ->
                diskCache.fileSystem.sink(editor.data).buffer().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val size = inputStream.read(buffer)
                        if (size == -1) {
                            break
                        }
                        sink.write(buffer, 0, size)
                    }
                }
            }
            successful = true
        } finally {
            if (!successful) {
                editor.abort()
            }
        }
        return editor.commitAndOpenSnapshot()
    }
}

private val sequentialReadMutex = Mutex()

/**
 * Most archives can only be read from the start, so reading from them concurrently has to go through
 * the same data again and again.
 */
suspend fun <T> Path.withSequentialRead(block: suspend () -> T): T =
    if (isArchivePath && !archiveSupportsRandomAccess) {
        sequentialReadMutex.withLock { block() }
    } else {
        block()
    }
