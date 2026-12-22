/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider

import java.net.URI
import java.nio.file.Path
import me.zhanghai.android.files.provider.linux.LinuxFileSystemProvider

/**
 * Always use this instead of [java.nio.file.Paths], which only knows the file system of the
 * platform and not ours.
 */
object Paths {
    fun get(first: String, vararg more: String): Path =
        LinuxFileSystemProvider.fileSystem.getPath(first, *more)

    fun get(uri: URI): Path {
        val scheme = requireNotNull(uri.scheme) { "Missing scheme" }
        return FileSystemProviders[scheme].getPath(uri)
    }
}
