/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.CloseableIterator
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel
import me.zhanghai.android.files.util.closeSafe
import me.zhanghai.android.files.util.findCauseByClass
import me.zhanghai.android.files.util.withInterruptCleared
import net.schmizz.keepalive.KeepAliveRunner
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.OpenFailException
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.verification.PromiscuousVerifier
import net.schmizz.sshj.userauth.UserAuthException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Collections
import java.util.EnumSet
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java8.nio.file.Path as Java8Path

object Client {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val SSH_WINDOW_SIZE = 8L * 1024 * 1024
    private const val SSH_MAX_PACKET_SIZE = 64 * 1024
    private const val KEEP_ALIVE_INTERVAL_SECONDS = 30
    private const val KEEP_ALIVE_MAX_COUNT = 3
    // OpenSSH allows 10 sessions per connection by default.
    private const val MAX_FILE_ENGINES = 3
    private const val COPY_DATA_LENGTH = 32L * 1024 * 1024
    private const val COPY_DATA_TIMEOUT_MILLIS = 5L * 60 * 1000

    @Volatile
    lateinit var authenticator: Authenticator

    private val clients = mutableMapOf<Authority, ClientEntry>()
    private val authorityLocks = ConcurrentHashMap<Authority, Any>()

    private val directoryFileAttributesCache =
        Collections.synchronizedMap(WeakHashMap<Path, FileAttributes>())

    @Throws(ClientException::class)
    fun access(path: Path, flags: Set<OpenMode>) {
        val file = open(path, flags, FileAttributes.EMPTY)
        try {
            file.close()
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    /**
     * Copies a regular file on the server via the OpenSSH `copy-data` extension without bouncing
     * bytes through the device. Returns `false` without leaving a target behind if unsupported.
     */
    @Throws(ClientException::class, InterruptedIOException::class)
    fun copyData(
        source: Path,
        target: Path,
        targetFlags: Set<OpenMode>,
        targetAttributes: FileAttributes,
        listener: ((Long) -> Unit)?
    ): Boolean {
        if (target.authority != source.authority) {
            return false
        }
        val entry = getClientEntry(source.authority)
        if (!entry.engine.hasServerExtension("copy-data")) {
            return false
        }
        // Servers serialize requests per SFTP session, so use a dedicated temporary session.
        val engine = try {
            SenderEngine.open(entry.sshClient)
        } catch (e: IOException) {
            e.printStackTrace()
            return false
        }
        var supported = true
        try {
            val sourceFlags = EnumSet.of(OpenMode.READ)
            engine.open(source.remotePath, sourceFlags, FileAttributes.EMPTY).use { sourceFile ->
                val targetFile = engine.open(target.remotePath, targetFlags, targetAttributes)
                var successful = false
                try {
                    val size = sourceFile.length()
                    var offset = 0L
                    while (true) {
                        if (Thread.interrupted()) {
                            throw InterruptedIOException()
                        }
                        // A final length of 0 copies through EOF even if size changed.
                        val length = (size - offset).coerceIn(0L, COPY_DATA_LENGTH)
                        val request = engine.newExtendedRequest("copy-data")
                            .putString(sourceFile.rawHandle)
                            .putUInt64(offset)
                            .putUInt64(length)
                            .putString(targetFile.rawHandle)
                            .putUInt64(offset)
                        try {
                            engine.request(request)
                                .retrieve(COPY_DATA_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                                .ensureStatusPacketIsOK()
                        } catch (e: SFTPException) {
                            if (offset == 0L && (e.statusCode == Response.StatusCode.OP_UNSUPPORTED
                                    || e.statusCode == Response.StatusCode.FAILURE)) {
                                e.printStackTrace()
                                supported = false
                                break
                            }
                            throw e
                        }
                        if (length == 0L) {
                            break
                        }
                        offset += length
                        listener?.invoke(length)
                    }
                    successful = supported
                } finally {
                    withInterruptCleared {
                        try {
                            targetFile.close()
                        } catch (e: IOException) {
                            if (successful) {
                                successful = false
                                throw e
                            }
                            e.printStackTrace()
                        } finally {
                            if (!successful) {
                                try {
                                    engine.remove(target.remotePath)
                                } catch (e: IOException) {
                                    e.printStackTrace()
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            if (e.findCauseByClass<InterruptedException>() != null) {
                throw InterruptedIOException().apply { initCause(e) }
            }
            throw ClientException(e)
        } finally {
            engine.closeSafe()
        }
        if (supported) {
            LocalWatchService.onEntryCreated(target as Java8Path)
        }
        return supported
    }

    @Throws(ClientException::class)
    fun lstat(path: Path): FileAttributes {
        val client = getClient(path.authority)
        synchronized(directoryFileAttributesCache) {
            directoryFileAttributesCache[path]?.let {
                return it.also { directoryFileAttributesCache -= path }
            }
        }
        return try {
            client.lstat(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun mkdir(path: Path, attributes: FileAttributes) {
        val client = getClient(path.authority)
        try {
            client.sftpEngine.makeDir(path.remotePath, attributes)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(ClientException::class)
    private fun open(path: Path, flags: Set<OpenMode>, attributes: FileAttributes): RemoteFile {
        val client = getClient(path.authority)
        return try {
            client.open(path.remotePath, flags, attributes)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun openByteChannel(
        path: Path,
        flags: Set<OpenMode>,
        attributes: FileAttributes
    ): SeekableByteChannel {
        val entry = getClientEntry(path.authority)
        val fileEngine = acquireFileEngine(entry)
        val file = try {
            fileEngine.open(path.remotePath, flags, attributes)
        } catch (e: IOException) {
            fileEngine.openFileCount.decrementAndGet()
            throw ClientException(e)
        }
        file.onClosed = { fileEngine.openFileCount.decrementAndGet() }
        val isAppend = flags.contains(OpenMode.APPEND)
        val isWritable = flags.contains(OpenMode.WRITE) || isAppend
        return NotifyEntryModifiedSeekableByteChannel(
            FileByteChannel(
                file = file,
                isAppend = isAppend,
                isWritable = isWritable,
                initialChunkSize = entry.maxReadLength,
                chunkSizeKnown = entry.hasKnownMaxReadLength,
                maxWriteChunkSize = entry.maxWriteLength,
                writeChunkSizeKnown = entry.hasKnownMaxWriteLength,
                onServerMaxReadLength = { learned ->
                    entry.maxReadLength = learned
                    entry.hasKnownMaxReadLength = true
                }
            ), path as Java8Path,
            isModified = flags.contains(OpenMode.CREAT) || flags.contains(OpenMode.TRUNC)
        )
    }

    @Throws(ClientException::class)
    fun openDirectoryIterator(path: Path): CloseableIterator<Path> {
        val entry = getClientEntry(path.authority)
        return openDirectoryEntryIterator(
            path,
            { RemoteDirectoryReader.open(entry.engine, path.remotePath) }
        ) { child, attributes ->
            // The attributes here are from lstat().
            // https://github.com/openssh/openssh-portable/blob/71241fc05db4bbb11bb29340b44b92e2575373d8/sftp-server.c#L1110
            directoryFileAttributesCache[child] = attributes
        }
    }

    @Throws(ClientException::class)
    fun readlink(path: Path): String {
        val client = getClient(path.authority)
        return try {
            client.readlink(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun realpath(path: Path): Path {
        val client = getClient(path.authority)
        val realPath = try {
            client.canonicalize(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        return path.resolve(realPath)
    }

    @Throws(ClientException::class)
    fun remove(path: Path) {
        val attributes = lstat(path)
        val isDirectory = attributes.type == FileMode.Type.DIRECTORY
        if (isDirectory) {
            rmdir(path)
        } else {
            unlink(path)
        }
    }

    // Note that unlike POSIX rename(), this won't overwrite an existing file.
    @Throws(ClientException::class)
    fun rename(path: Path, newPath: Path) {
        if (newPath.authority != path.authority) {
            throw ClientException(
                SFTPException(Response.StatusCode.FAILURE, "Paths aren't on the same authority")
            )
        }
        val client = getClient(path.authority)
        try {
            client.rename(path.remotePath, newPath.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        directoryFileAttributesCache -= path
        directoryFileAttributesCache -= newPath
        LocalWatchService.onEntryDeleted(path as Java8Path)
        LocalWatchService.onEntryCreated(newPath as Java8Path)
    }

    @Throws(ClientException::class)
    fun rmdir(path: Path) {
        val client = getClient(path.authority)
        try {
            client.rmdir(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        directoryFileAttributesCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(ClientException::class)
    fun scandir(path: Path): List<Path> =
        openDirectoryIterator(path).use { it.asSequence().toList() }

    @Throws(ClientException::class)
    fun setstat(path: Path, attributes: FileAttributes) {
        val client = getClient(path.authority)
        try {
            client.setattr(path.remotePath, attributes)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        directoryFileAttributesCache -= path
        LocalWatchService.onEntryModified(path as Java8Path)
    }

    @Throws(ClientException::class)
    fun stat(path: Path): FileAttributes {
        val client = getClient(path.authority)
        synchronized(directoryFileAttributesCache) {
            directoryFileAttributesCache[path]?.let {
                if (it.type != FileMode.Type.SYMLINK) {
                    return it.also { directoryFileAttributesCache -= path }
                }
            }
        }
        return try {
            client.stat(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun symlink(link: Path, target: String) {
        val client = getClient(link.authority)
        try {
            client.symlink(link.remotePath, target)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        LocalWatchService.onEntryCreated(link as Java8Path)
    }

    @Throws(ClientException::class)
    fun unlink(path: Path) {
        val client = getClient(path.authority)
        try {
            client.rm(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        directoryFileAttributesCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(ClientException::class)
    private fun getClient(authority: Authority): SFTPClient = getClientEntry(authority).sftpClient

    private fun lockFor(authority: Authority): Any =
        authorityLocks.computeIfAbsent(authority) { Any() }

    // File data uses its own SFTP sessions where allowed, so interactive metadata calls do not sit
    // behind megabytes of in-flight read/write packets. Servers serialize requests per session, so
    // files opened at the same time are also spread across a few of them.
    @Throws(ClientException::class)
    private fun acquireFileEngine(entry: ClientEntry): SenderEngine =
        synchronized(entry) {
            entry.fileEngines.removeAll { !it.subsystem.isOpen }
            val leastBusyEngine = entry.fileEngines.minByOrNull { it.openFileCount.get() }
            val canOpenEngine = entry.fileEngines.size < entry.maxFileEngines
            val engine = when {
                leastBusyEngine != null
                    && (leastBusyEngine.openFileCount.get() == 0 || !canOpenEngine) ->
                    leastBusyEngine
                !canOpenEngine -> entry.engine
                else ->
                    try {
                        SenderEngine.open(entry.sshClient).also { entry.fileEngines += it }
                    } catch (e: IOException) {
                        if (Thread.currentThread().isInterrupted
                            || (leastBusyEngine == null && e !is OpenFailException)) {
                            throw ClientException(e)
                        }
                        // The server refuses another session, so make do with what we have.
                        e.printStackTrace()
                        entry.maxFileEngines = entry.fileEngines.size
                        leastBusyEngine ?: entry.engine
                    }
            }
            engine.also { it.openFileCount.incrementAndGet() }
        }

    internal fun createSshClient(): SSHClient =
        SSHClient(SftpSshConfig()).apply {
            socketFactory = BufferedSocketFactory()
            connectTimeout = CONNECT_TIMEOUT_MS
            addHostKeyVerifier(PromiscuousVerifier())
            // SSHJ only starts its keep-alive thread if this is set before connecting.
            (connection.keepAlive as KeepAliveRunner).apply {
                keepAliveInterval = KEEP_ALIVE_INTERVAL_SECONDS
                maxAliveCount = KEEP_ALIVE_MAX_COUNT
            }
        }

    @Throws(ClientException::class)
    private fun getClientEntry(authority: Authority): ClientEntry {
        synchronized(clients) {
            val entry = clients[authority]
            if (entry != null && entry.isAlive()) {
                return entry
            }
        }
        synchronized(lockFor(authority)) {
            val stale = synchronized(clients) {
                val entry = clients[authority]
                if (entry != null && entry.isAlive()) {
                    return entry
                }
                clients.remove(authority)
            }
            stale?.closeSafe()
            val authentication = authenticator.getAuthentication(authority)
                ?: throw ClientException("No authentication found for $authority")
            val sshClient = createSshClient()
            try {
                sshClient.connect(authority.host, authority.port)
            } catch (e: IOException) {
                sshClient.closeSafe()
                throw ClientException(e)
            }
            try {
                sshClient.auth(authority.username, authentication.toAuthMethod())
            } catch (e: UserAuthException) {
                sshClient.closeSafe()
                throw ClientException(e)
            } catch (e: TransportException) {
                sshClient.closeSafe()
                throw ClientException(e)
            }
            val engine: SenderEngine
            val sftpClient: SFTPClient
            try {
                sshClient.connection.windowSize = SSH_WINDOW_SIZE
                sshClient.connection.maxPacketSize = SSH_MAX_PACKET_SIZE
                engine = SenderEngine.open(sshClient)
                sftpClient = SFTPClient(engine)
            } catch (e: IOException) {
                sshClient.closeSafe()
                throw ClientException(e)
            }
            val limits = queryServerLimits(sftpClient)
            val newEntry = ClientEntry(
                sshClient = sshClient,
                engine = engine,
                sftpClient = sftpClient,
                maxReadLength = limits.maxReadLength,
                maxWriteLength = limits.maxWriteLength,
                hasKnownMaxReadLength = limits.hasKnownMaxReadLength,
                hasKnownMaxWriteLength = limits.hasKnownMaxWriteLength
            )
            synchronized(clients) {
                clients[authority] = newEntry
            }
            return newEntry
        }
    }

    internal data class ServerLimits(
        val maxReadLength: Int = FileByteChannel.DEFAULT_READ_CHUNK_SIZE,
        val maxWriteLength: Int = FileByteChannel.DEFAULT_WRITE_CHUNK_SIZE,
        val hasKnownMaxReadLength: Boolean = false,
        val hasKnownMaxWriteLength: Boolean = false
    )

    internal fun queryServerLimits(sftpClient: SFTPClient): ServerLimits {
        val engine = sftpClient.sftpEngine
        if (!engine.supportsServerExtension("limits", "openssh.com")) {
            return ServerLimits()
        }
        return try {
            val response = engine.request(engine.newExtendedRequest("limits@openssh.com"))
                .retrieve(engine.timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (response.type != PacketType.EXTENDED_REPLY) {
                return ServerLimits()
            }
            // RFC / OpenSSH limits@openssh.com reply:
            // uint64 max-packet-len, max-read-len, max-write-len, max-open-handles
            response.readUInt64() // max-packet-len
            val rawMaxReadLen = response.readUInt64()
            val rawMaxWriteLen = response.readUInt64()
            response.readUInt64() // max-open-handles
            val hasRead = rawMaxReadLen > 0L
            val hasWrite = rawMaxWriteLen > 0L
            ServerLimits(
                maxReadLength = if (hasRead) {
                    rawMaxReadLen.coerceIn(
                        FileByteChannel.MIN_CHUNK_SIZE.toLong(),
                        FileByteChannel.MAX_READ_CHUNK_SIZE.toLong()
                    ).toInt()
                } else {
                    FileByteChannel.DEFAULT_READ_CHUNK_SIZE
                },
                maxWriteLength = if (hasWrite) {
                    rawMaxWriteLen.coerceIn(
                        FileByteChannel.MIN_CHUNK_SIZE.toLong(),
                        FileByteChannel.MAX_WRITE_CHUNK_SIZE.toLong()
                    ).toInt()
                } else {
                    FileByteChannel.DEFAULT_WRITE_CHUNK_SIZE
                },
                hasKnownMaxReadLength = hasRead,
                hasKnownMaxWriteLength = hasWrite
            )
        } catch (_: IOException) {
            ServerLimits()
        }
    }

    private class ClientEntry(
        val sshClient: SSHClient,
        val engine: SenderEngine,
        val sftpClient: SFTPClient,
        val fileEngines: MutableList<SenderEngine> = mutableListOf(),
        var maxFileEngines: Int = MAX_FILE_ENGINES,
        @Volatile var maxReadLength: Int,
        @Volatile var maxWriteLength: Int,
        @Volatile var hasKnownMaxReadLength: Boolean,
        @Volatile var hasKnownMaxWriteLength: Boolean
    ) {
        // The transport only notices a closed socket after a while.
        fun isAlive(): Boolean =
            sshClient.isConnected && !sshClient.socket.isClosed && engine.subsystem.isOpen

        fun closeSafe() {
            synchronized(this) {
                fileEngines.forEach { it.closeSafe() }
                fileEngines.clear()
            }
            sftpClient.closeSafe()
            sshClient.closeSafe()
        }
    }

    interface Path {
        val authority: Authority
        val remotePath: String
        fun resolve(other: String): Path
    }
}
