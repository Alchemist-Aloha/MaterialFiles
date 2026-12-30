/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.Process
import android.os.StrictMode
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import java.nio.channels.SeekableByteChannel
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.FileSystemLoopException
import java.nio.file.NoSuchFileException
import java.nio.file.OpenOption
import java.nio.file.Path
import me.zhanghai.android.files.provider.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.storageManager
import me.zhanghai.android.files.filelist.isRemotePath
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.InvalidFileNameException
import me.zhanghai.android.files.provider.common.IsDirectoryException
import me.zhanghai.android.files.provider.common.ReopeningByteChannel
import me.zhanghai.android.files.provider.common.force
import me.zhanghai.android.files.provider.common.getLastModifiedTime
import me.zhanghai.android.files.provider.common.isForceable
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.provider.document.documentUri
import me.zhanghai.android.files.provider.document.isDocumentPath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.linux.syscall.SyscallException
import me.zhanghai.android.files.util.closeSafe
import me.zhanghai.android.files.util.hasBits
import me.zhanghai.android.files.util.withoutPenaltyDeathOnNetwork
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.atomic.AtomicInteger

class FileProvider : ContentProvider() {
    private lateinit var callbackThreads: Array<HandlerThread>
    private lateinit var callbackHandlers: Array<Handler>
    private val nextCallbackHandlerIndex = AtomicInteger()

    override fun onCreate(): Boolean {
        callbackThreads = Array(CALLBACK_THREAD_COUNT) { index ->
            HandlerThread("FileProvider.CallbackThread-$index").apply { start() }
        }
        callbackHandlers = Array(CALLBACK_THREAD_COUNT) { index ->
            Handler(callbackThreads[index].looper)
        }
        return true
    }

    override fun shutdown() {
        callbackThreads.forEach { it.quitSafely() }
    }

    private fun nextCallbackHandler(): Handler {
        val index = (nextCallbackHandlerIndex.getAndIncrement() and Int.MAX_VALUE) %
            callbackHandlers.size
        return callbackHandlers[index]
    }

    override fun attachInfo(context: Context, info: ProviderInfo) {
        super.attachInfo(context, info)

        if (info.exported) {
            throw SecurityException("Provider must not be exported")
        }
        if (!info.grantUriPermissions) {
            throw SecurityException("Provider must grant uri permissions")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<String?>?,
        selection: String?,
        selectionArgs: Array<String?>?,
        sortOrder: String?
    ): Cursor? {
        // ContentProvider has already checked granted permissions
        val projectionColumns = projection ?: getDefaultProjection()
        val path = uri.fileProviderPath
        val columns = mutableListOf<String>()
        val values = mutableListOf<Any?>()
        loop@ for (column in projectionColumns) {
            @Suppress("DEPRECATION")
            when (column) {
                OpenableColumns.DISPLAY_NAME -> {
                    columns += column
                    values += path.fileName.toString()
                }
                OpenableColumns.SIZE -> {
                    val size = try {
                        path.size()
                    } catch (e: IOException) {
                        e.printStackTrace()
                        null
                    }
                    columns += column
                    values += size
                }
                MediaStore.MediaColumns.DATA -> {
                    val file = try {
                        path.toFile()
                    } catch (e: UnsupportedOperationException) {
                        continue@loop
                    }
                    columns += column
                    values += file.absolutePath
                }
                // TODO: We should actually implement a DocumentsProvider since we are handling
                //  ACTION_OPEN_DOCUMENT.
                DocumentsContract.Document.COLUMN_MIME_TYPE -> {
                    columns += column
                    values += MimeType.guessFromPath(path.toString()).value
                }
                DocumentsContract.Document.COLUMN_LAST_MODIFIED -> {
                    val lastModified = try {
                        path.getLastModifiedTime().toMillis()
                    } catch (e: IOException) {
                        e.printStackTrace()
                        null
                    }
                    columns += column
                    values += lastModified
                }
            }
        }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(values)
        }
    }

    private fun getDefaultProjection(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            && Binder.getCallingUid() == Process.SYSTEM_UID) {
            // com.android.internal.app.ChooserActivity.queryResolver() in Q queries with a null
            // projection (meaning all columns) on main thread but only actually needs the display
            // name (and document flags). However if we do return all the columns, we may perform
            // network requests and crash it due to StrictMode. So just work around by only
            // returning the display name in this case.
            CHOOSER_ACTIVITY_DEFAULT_PROJECTION
        } else {
            DEFAULT_PROJECTION
        }

    override fun getType(uri: Uri): String? {
        val path = uri.fileProviderPath
        return MimeType.guessFromPath(path.toString()).value
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("No external inserts")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?
    ): Int {
        throw UnsupportedOperationException("No external updates")
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?
    ): Int {
        throw UnsupportedOperationException("No external deletes")
    }

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        // ContentProvider has already checked granted permissions
        val path = uri.fileProviderPath
        val modeBits = ParcelFileDescriptor.parseMode(mode)
        if (path.canOpenDirectly(modeBits)) {
            return ParcelFileDescriptor.open(path.toFile(), modeBits)
        }
        val options = modeBits.toOpenOptions()
        if (path.isArchivePath && options == setOf(StandardOpenOption.READ)) {
            return try {
                path.openExtracted()
            } catch (e: IOException) {
                throw e.toFileNotFoundException()
            }
        }
        val channel = try {
            // Strict mode thread policy is passed through binder, but some apps (notably music
            // players) like to open file on their main thread.
            StrictMode::class.withoutPenaltyDeathOnNetwork {
                if (path.isRemotePath && options == setOf(StandardOpenOption.READ)) {
                    path.newReopeningByteChannel()
                } else {
                    path.newByteChannel(options)
                }
            }
        } catch (e: IOException) {
            throw e.toFileNotFoundException()
        }
        OpenFileService.onFileOpened()
        return try {
            storageManager.openProxyFileDescriptor(
                modeBits, ChannelCallback(channel), nextCallbackHandler()
            )
        } catch (e: Exception) {
            channel.closeSafe()
            OpenFileService.onFileReleased()
            throw if (e is IOException) e.toFileNotFoundException() else e
        }
    }

    private fun Path.canOpenDirectly(mode: Int): Boolean {
        if (!isLinuxPath) {
            return false
        }
        val file = toFile()
        val readOnly = mode.hasBits(ParcelFileDescriptor.MODE_READ_ONLY)
        val writeOnly = mode.hasBits(ParcelFileDescriptor.MODE_WRITE_ONLY)
        val readWrite = mode.hasBits(ParcelFileDescriptor.MODE_READ_WRITE)
        val needRead = readOnly || readWrite
        val needWrite = writeOnly || readWrite
        return !((needRead && !file.canRead()) || (needWrite && !file.canWrite()))
    }

    /** Archives don't support random access, so extract to a file that is gone once closed. */
    @Throws(IOException::class)
    private fun Path.openExtracted(): ParcelFileDescriptor {
        val file = File.createTempFile("archive", null, context!!.cacheDir)
        try {
            newInputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            file.delete()
        }
    }

    @Throws(IOException::class)
    private fun Path.newReopeningByteChannel(): SeekableByteChannel {
        val attributes = readAttributes(BasicFileAttributes::class.java)
        return ReopeningByteChannel(newByteChannel(StandardOpenOption.READ)) {
            val newAttributes = readAttributes(BasicFileAttributes::class.java)
            // Never continue with the content of a different file.
            if (newAttributes.size() != attributes.size()
                || newAttributes.lastModifiedTime() != attributes.lastModifiedTime()) {
                throw ReopeningByteChannel.FileChangedException(
                    "File changed while reopening: $this"
                )
            }
            newByteChannel(StandardOpenOption.READ)
        }
    }

    private fun Int.toOpenOptions(): Set<OpenOption> =
        mutableSetOf<OpenOption>().apply {
            // May be "r" for read-only access, "rw" for read and write access, or "rwt" for
            // read and write access that truncates any existing file.
            require(!hasBits(ParcelFileDescriptor.MODE_APPEND)) { "mode ${this@toOpenOptions}" }
            if (hasBits(ParcelFileDescriptor.MODE_READ_ONLY)
                || hasBits(ParcelFileDescriptor.MODE_READ_WRITE)) {
                this += StandardOpenOption.READ
            }
            if (hasBits(ParcelFileDescriptor.MODE_WRITE_ONLY)
                || hasBits(ParcelFileDescriptor.MODE_READ_WRITE)) {
                this += StandardOpenOption.WRITE
            }
            if (hasBits(ParcelFileDescriptor.MODE_CREATE)) {
                this += StandardOpenOption.CREATE
            }
            if (hasBits(ParcelFileDescriptor.MODE_TRUNCATE)) {
                this += StandardOpenOption.TRUNCATE_EXISTING
            }
        }

    private fun IOException.toFileNotFoundException(): FileNotFoundException =
        if (this is FileNotFoundException) {
            this
        } else {
            FileNotFoundException(message).apply { initCause(this@toFileNotFoundException) }
        }

    private class ChannelCallback(
        private val channel: SeekableByteChannel
    ) : ProxyFileDescriptorCallback() {
        private var released = false

        @Throws(ErrnoException::class)
        override fun onGetSize(): Long {
            ensureNotReleased()
            return try {
                channel.size()
            } catch (e: IOException) {
                throw e.toErrnoException()
            }
        }

        @Throws(ErrnoException::class)
        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            ensureNotReleased()
            OpenFileService.onFileRead()
            return try {
                channel.readFullyAt(offset, ByteBuffer.wrap(data, 0, size))
            } catch (e: IOException) {
                throw e.toErrnoException()
            }
        }

        @Throws(ErrnoException::class)
        override fun onWrite(offset: Long, size: Int, data: ByteArray): Int {
            ensureNotReleased()
            return try {
                channel.position(offset)
                channel.write(ByteBuffer.wrap(data, 0, size))
            } catch (e: IOException) {
                throw e.toErrnoException()
            }
        }

        @Throws(ErrnoException::class)
        override fun onFsync() {
            ensureNotReleased()
            if (channel.isForceable) {
                try {
                    channel.force(true)
                } catch (e: IOException) {
                    throw e.toErrnoException()
                }
            }
        }

        @Throws(ErrnoException::class)
        private fun ensureNotReleased() {
            if (released) {
                throw ErrnoException(null, OsConstants.EBADF)
            }
        }

        override fun onRelease() {
            if (released) {
                return
            }
            try {
                channel.close()
            } catch (e: IOException) {
                e.printStackTrace()
            }
            released = true
            OpenFileService.onFileReleased()
        }

        private fun IOException.toErrnoException(): ErrnoException {
            val cause = cause
            return if (this is FileSystemException && cause is SyscallException) {
                ErrnoException(cause.functionName, cause.errno, this)
            } else {
                val errno = when (this) {
                    is AccessDeniedException -> OsConstants.EPERM
                    is FileSystemLoopException -> OsConstants.ELOOP
                    is InvalidFileNameException -> OsConstants.EINVAL
                    is IsDirectoryException -> OsConstants.EISDIR
                    is NoSuchFileException -> OsConstants.ENOENT
                    is ClosedByInterruptException, is InterruptedIOException -> OsConstants.EINTR
                    else -> OsConstants.EIO
                }
                ErrnoException(message, errno, this)
            }
        }
    }

    companion object {
        private val DEFAULT_PROJECTION = arrayOf(
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE,
            MediaStore.MediaColumns.DATA,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        private val CHOOSER_ACTIVITY_DEFAULT_PROJECTION = arrayOf(
            OpenableColumns.DISPLAY_NAME
        )

        private const val CALLBACK_THREAD_COUNT = 4
    }
}

/**
 * Unlike [SeekableByteChannel.read] which may not fill the buffer and returns -1 upon end-of-stream,
 * this reads as much as possible unless end-of-stream is reached.
 */
@Throws(IOException::class)
internal fun SeekableByteChannel.readFullyAt(position: Long, buffer: ByteBuffer): Int {
    // Always set the position, because where a failed read has left the channel is unknown.
    position(position)
    val bufferPosition = buffer.position()
    while (buffer.hasRemaining()) {
        if (read(buffer) == -1) {
            break
        }
    }
    return buffer.position() - bufferPosition
}

val Path.fileProviderUri: Uri
    get() {
        // Try avoid going through FUSE two times, which is bad for media playback.
        if (isDocumentPath) {
            try {
                return documentUri
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
        val uriPath = Uri.encode(toUri().toString())
        return Uri.Builder()
            .scheme(ContentResolver.SCHEME_CONTENT)
            .authority(BuildConfig.FILE_PROVIDIER_AUTHORITY)
            .path(uriPath)
            .build()
    }

private val Uri.fileProviderPath: Path
    get() {
        // Strip the prepended slash. A slash is always prepended because our Uri path starts with
        // our URI scheme, which can never start with a slash; but our Uri has an authority so its
        // path must start with a slash.
        val uriPath = Uri.decode(path).substring(1)
        return Paths.get(URI.create(uriPath))
    }
