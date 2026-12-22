/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

data class FileJobProgress(
    val transferredSize: Long = 0L,
    val totalSize: Long = -1L,
    val bytesPerSecond: Long = 0L,
    val isFinished: Boolean = false
)
