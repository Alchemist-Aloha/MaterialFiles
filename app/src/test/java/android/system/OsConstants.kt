/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

@file:Suppress("FunctionName", "unused")

package android.system

/** File modes for unit tests, because android.jar only has stubs that throw. */
object OsConstants {
    const val S_IFMT = 0xF000
    const val S_IFSOCK = 0xC000
    const val S_IFLNK = 0xA000
    const val S_IFREG = 0x8000
    const val S_IFBLK = 0x6000
    const val S_IFDIR = 0x4000
    const val S_IFCHR = 0x2000
    const val S_IFIFO = 0x1000
    const val S_ISUID = 0x800
    const val S_ISGID = 0x400
    const val S_ISVTX = 0x200
    const val S_IRWXU = 0x1C0
    const val S_IRUSR = 0x100
    const val S_IWUSR = 0x80
    const val S_IXUSR = 0x40
    const val S_IRWXG = 0x38
    const val S_IRGRP = 0x20
    const val S_IWGRP = 0x10
    const val S_IXGRP = 0x8
    const val S_IRWXO = 0x7
    const val S_IROTH = 0x4
    const val S_IWOTH = 0x2
    const val S_IXOTH = 0x1

    @JvmStatic
    fun S_ISSOCK(mode: Int): Boolean = mode and S_IFMT == S_IFSOCK

    @JvmStatic
    fun S_ISLNK(mode: Int): Boolean = mode and S_IFMT == S_IFLNK

    @JvmStatic
    fun S_ISREG(mode: Int): Boolean = mode and S_IFMT == S_IFREG

    @JvmStatic
    fun S_ISBLK(mode: Int): Boolean = mode and S_IFMT == S_IFBLK

    @JvmStatic
    fun S_ISDIR(mode: Int): Boolean = mode and S_IFMT == S_IFDIR

    @JvmStatic
    fun S_ISCHR(mode: Int): Boolean = mode and S_IFMT == S_IFCHR

    @JvmStatic
    fun S_ISFIFO(mode: Int): Boolean = mode and S_IFMT == S_IFIFO
}
