/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import android.os.ParcelFileDescriptor
import java.nio.channels.FileChannel
import me.zhanghai.android.files.compat.NioUtilsCompat
import me.zhanghai.android.files.provider.linux.syscall.Syscall
import me.zhanghai.android.files.provider.linux.syscall.SyscallException
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import kotlin.reflect.KClass

fun KClass<FileChannel>.open(fd: FileDescriptor, flags: Int): FileChannel {
    val closeable = Closeable {
        try {
            Syscall.close(fd)
        } catch (e: SyscallException) {
            throw IOException(e)
        }
    }
    return NioUtilsCompat.newFileChannel(closeable, fd, flags)
}

fun KClass<FileChannel>.open(pfd: ParcelFileDescriptor, mode: String): FileChannel =
    NioUtilsCompat.newFileChannel(
        pfd, pfd.fileDescriptor,
        ParcelFileDescriptor::class.modeToFlags(ParcelFileDescriptor.parseMode(mode))
    )
