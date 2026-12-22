/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import me.zhanghai.android.files.util.closeSafe
import net.schmizz.concurrent.Promise
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.Request
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPEngine
import net.schmizz.sshj.sftp.SFTPException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * An SFTP session that sends every request from a dedicated non-interruptible daemon thread.
 *
 * Interrupting a thread while writing an SSH packet can leave a partial request on the wire and
 * break the session for every other handle. By isolating sends onto a single thread, cancelling
 * a caller only stops waiting for its future, and a stuck socket write is torn down after
 * `2 * timeoutMs`.
 */
class SenderEngine private constructor(private val sshClient: SSHClient) : SFTPEngine(sshClient) {
    private val executor = ThreadPoolExecutor(
        1, 1, THREAD_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()
    ) { Thread(it, "SenderEngine").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }

    /** Files opened through [Client.openByteChannel], for balancing them across sessions. */
    val openFileCount = AtomicInteger()

    /** Drops the connection without waiting for the server, failing everything that uses it. */
    fun disconnect() {
        sshClient.socket.closeSafe()
    }

    @Throws(IOException::class)
    override fun request(request: Request): Promise<Response, SFTPException> =
        request(request, isCancellable = true)

    @Throws(IOException::class)
    fun request(request: Request, isCancellable: Boolean): Promise<Response, SFTPException> {
        val future = try {
            executor.submit(Callable {
                try {
                    super@SenderEngine.request(request)
                } catch (e: IOException) {
                    closeSafe()
                    throw e
                }
            })
        } catch (e: RejectedExecutionException) {
            throw IOException("SFTP session is closed", e)
        }
        try {
            return future.get(2 * timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            // The socket itself stopped accepting data (keep-alive cannot run while the write lock
            // is held), so close the socket to unblock callers immediately.
            disconnect()
            throw IOException("Timed out sending an SFTP request", e)
        } catch (e: InterruptedException) {
            if (isCancellable) {
                future.cancel(false)
            }
            Thread.currentThread().interrupt()
            throw InterruptedIOException().apply { initCause(e) }
        } catch (e: ExecutionException) {
            val cause = e.cause
            throw if (cause is IOException) cause else IOException(cause)
        }
    }

    @Throws(IOException::class)
    override fun open(path: String, modes: Set<OpenMode>, attributes: FileAttributes): File {
        val request = newRequest(PacketType.OPEN)
            .putString(path, sub.remoteCharset)
            .putUInt32FromInt(OpenMode.toMask(modes))
            .putFileAttributes(attributes)
        val handle = request(request).retrieve(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .ensurePacketTypeIs(PacketType.HANDLE)
            .readBytes()
        return File(this, path, handle)
    }

    // Unlike SFTPEngine.supportsServerExtension(), this also handles domain-less extensions such
    // as OpenSSH's "copy-data".
    fun hasServerExtension(name: String): Boolean = serverExtensions.containsKey(name)

    override fun close() {
        try {
            super.close()
        } finally {
            executor.shutdown()
        }
    }

    class File(
        val engine: SenderEngine,
        path: String,
        handle: ByteArray
    ) : RemoteFile(engine, path, handle) {
        val rawHandle: ByteArray
            get() = handle

        var onClosed: (() -> Unit)? = null

        public override fun newRequest(type: PacketType): Request = super.newRequest(type)

        @Throws(IOException::class)
        override fun close() {
            try {
                // Closing after an interrupt still has to reach the server, or it would keep the
                // file open until the session ends.
                engine.request(newRequest(PacketType.CLOSE), isCancellable = false)
                    .retrieve(engine.timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .ensureStatusPacketIsOK()
            } finally {
                onClosed?.invoke()
                onClosed = null
            }
        }
    }

    companion object {
        private const val THREAD_KEEP_ALIVE_SECONDS = 30L

        @Throws(IOException::class)
        fun open(sshClient: SSHClient): SenderEngine {
            val engine = SenderEngine(sshClient)
            try {
                engine.init()
            } catch (e: IOException) {
                engine.closeSafe()
                throw e
            }
            return engine
        }
    }
}
