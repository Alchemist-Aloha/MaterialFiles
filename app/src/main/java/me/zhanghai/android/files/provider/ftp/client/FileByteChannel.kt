/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import kotlinx.coroutines.Dispatchers
import me.zhanghai.android.files.compat.nullInputStream
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.ByteBufferInputStream
import me.zhanghai.android.files.provider.common.EMPTY
import me.zhanghai.android.files.provider.common.readFully
import org.apache.commons.net.ftp.FTPClient
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer

class FileByteChannel(
    client: FTPClient,
    private val acquireClient: () -> FTPClient,
    private val releaseClient: (client: FTPClient, isBroken: Boolean) -> Unit,
    private val path: String,
    isAppend: Boolean
) : AbstractFileByteChannel(isAppend, joinCancelledRead = true) {
    // Reads share one connection, and have to run in order to share one transfer.
    override val readDispatcher = Dispatchers.IO.limitedParallelism(1)

    /** Null after the connection was lost, until the next operation. */
    private var client: FTPClient? = client
    private val clientLock = Any()

    // Kept open across sequential reads, because starting a transfer takes several round trips.
    private var readStream: InputStream? = null
    private var readStreamPosition = 0L

    // Reads queued past the end of the file shouldn't each start a transfer.
    private var endPosition = Long.MAX_VALUE

    @Throws(IOException::class)
    override fun onRead(position: Long, size: Int): ByteBuffer =
        synchronized(clientLock) {
            try {
                readLocked(position, size)
            } catch (e: NegativeReplyCodeException) {
                throw e
            } catch (e: IOException) {
                // The server may have dropped a connection that was idle, e.g. a paused video.
                e.printStackTrace()
                readLocked(position, size)
            }
        }

    @Throws(IOException::class)
    private fun readLocked(position: Long, size: Int): ByteBuffer {
        if (Thread.interrupted()) {
            throw InterruptedIOException()
        }
        if (position > endPosition) {
            return ByteBuffer::class.EMPTY
        }
        return useClientLocked { client ->
            if (readStreamPosition != position) {
                closeReadStreamLocked(client)
            }
            val inputStream = readStream ?: run {
                client.restartOffset = position
                (client.retrieveFileStream(path) ?: client.throwNegativeReplyCodeException())
                    .also {
                        readStream = it
                        readStreamPosition = position
                    }
            }
            val destination = ByteBuffer.allocate(size)
            val limit =
                inputStream.readFully(destination.array(), destination.arrayOffset(), size)
            readStreamPosition += limit
            if (limit < size) {
                if (!closeReadStreamLocked(client)) {
                    // A transfer aborted by the server also ends the stream.
                    throw IOException(client.createNegativeReplyCodeException())
                }
                endPosition = readStreamPosition
            }
            destination.limit(limit)
            destination
        }
    }

    /** @return Whether the file was fully read, if there was a stream. */
    @Throws(IOException::class)
    private fun closeReadStreamLocked(client: FTPClient): Boolean {
        val inputStream = readStream ?: return true
        readStream = null
        inputStream.close()
        // We will likely close the input stream before the file is fully read and it will result in
        // a false return value here, but that's totally fine.
        return client.completePendingCommand()
    }

    @Throws(IOException::class)
    private inline fun <R> useClientLocked(block: (FTPClient) -> R): R {
        val client = client ?: acquireClient().also { client = it }
        try {
            return block(client)
        } catch (t: Throwable) {
            if (t !is NegativeReplyCodeException) {
                readStream = null
                this.client = null
                releaseClient(client, true)
            }
            throw t
        }
    }

    /** Runs a command, which can't be sent while there is a transfer. */
    @Throws(IOException::class)
    private inline fun <R> useIdleClient(block: (FTPClient) -> R): R =
        synchronized(clientLock) {
            endPosition = Long.MAX_VALUE
            useClientLocked { client ->
                closeReadStreamLocked(client)
                block(client)
            }
        }

    @Throws(IOException::class)
    override fun onWrite(position: Long, source: ByteBuffer) {
        useIdleClient { client ->
            client.restartOffset = position
            ByteBufferInputStream(source).use {
                if (!client.storeFile(path, it)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun onAppend(source: ByteBuffer) {
        useIdleClient { client ->
            client.restartOffset = 0
            ByteBufferInputStream(source).use {
                if (!client.appendFile(path, it)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun onTruncate(size: Long) {
        useIdleClient { client ->
            client.restartOffset = size
            InputStream::class.nullInputStream().use {
                if (!client.storeFile(path, it)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun onSize(): Long {
        val sizeString = useIdleClient { client ->
            client.getSize(path) ?: client.throwNegativeReplyCodeException()
        }
        return sizeString.toLongOrNull() ?: throw IOException("Invalid size $sizeString")
    }

    @Throws(IOException::class)
    override fun onClose() {
        synchronized(clientLock) {
            val client = client ?: return
            this.client = null
            val isBroken = try {
                closeReadStreamLocked(client)
                false
            } catch (e: IOException) {
                e.printStackTrace()
                true
            }
            releaseClient(client, isBroken)
        }
    }
}
