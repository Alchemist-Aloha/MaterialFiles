/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java.nio.file.attribute.FileTime

/**
 * Tells whether a directory needs to be loaded again from its last modified time, which changes when
 * a file inside is created, deleted or renamed.
 */
class DirectoryChangeDetector {
    private var lastModifiedTime: FileTime? = null

    private var isUnsettled = false

    /** The next time checked belongs to the files being loaded. */
    fun onLoad() {
        lastModifiedTime = null
    }

    fun onChecked(time: FileTime): Boolean {
        val oldTime = lastModifiedTime
        lastModifiedTime = time
        if (oldTime == null) {
            return false
        }
        val isChanged = time != oldTime
        // Servers often only keep whole seconds, so changes right after the one we noticed may not
        // have changed the time again, and one more load is needed once it stays the same.
        return (isChanged || isUnsettled).also { isUnsettled = isChanged }
    }
}
