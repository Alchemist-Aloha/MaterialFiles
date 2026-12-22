/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider

import java.nio.file.ProviderNotFoundException
import java.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.provider.archive.ArchiveFileSystemProvider
import me.zhanghai.android.files.provider.content.ContentFileSystemProvider
import me.zhanghai.android.files.provider.document.DocumentFileSystemProvider
import me.zhanghai.android.files.provider.ftp.FtpFileSystemProvider
import me.zhanghai.android.files.provider.ftp.FtpesFileSystemProvider
import me.zhanghai.android.files.provider.ftp.FtpsFileSystemProvider
import me.zhanghai.android.files.provider.linux.LinuxFileSystemProvider
import me.zhanghai.android.files.provider.root.isRunningAsRoot
import me.zhanghai.android.files.provider.sftp.SftpFileSystemProvider
import me.zhanghai.android.files.provider.smb.SmbFileSystemProvider
import me.zhanghai.android.files.provider.webdav.WebDavFileSystemProvider
import me.zhanghai.android.files.provider.webdav.WebDavsFileSystemProvider

object FileSystemProviders {
    /**
     * If set, WatchService implementations will skip processing any event data and simply send an
     * overflow event to all the registered keys upon successful read from the inotify fd. This can
     * help reducing the JNI and GC overhead when large amount of inotify events are generated.
     * Simply sending an overflow event to all the keys is okay because we use only one key per
     * service for WatchServicePathObservable.
     */
    @Volatile
    var overflowWatchEvents = false

    private val providers: List<FileSystemProvider> by lazy {
        buildList {
            add(LinuxFileSystemProvider)
            add(ArchiveFileSystemProvider)
            if (!isRunningAsRoot) {
                add(ContentFileSystemProvider)
                add(DocumentFileSystemProvider)
                add(FtpFileSystemProvider)
                add(FtpsFileSystemProvider)
                add(FtpesFileSystemProvider)
                add(SftpFileSystemProvider)
                add(SmbFileSystemProvider)
                add(WebDavFileSystemProvider)
                add(WebDavsFileSystemProvider)
            }
        }
    }

    operator fun get(scheme: String): FileSystemProvider =
        providers.find { it.scheme.equals(scheme, ignoreCase = true) }
            ?: throw ProviderNotFoundException(scheme)
}
