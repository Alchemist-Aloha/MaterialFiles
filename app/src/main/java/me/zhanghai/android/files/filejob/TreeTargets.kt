/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java.nio.file.Path
import me.zhanghai.android.files.provider.common.resolveForeign

/** Where to copy the files in a tree, given that the user may rename the copy of a directory. */
class TreeTargets(private val source: Path, private val target: Path) {
    private val directoryTargets = mutableMapOf<Path, Path>()

    fun onDirectoryCopied(directory: Path, target: Path) {
        directoryTargets[directory] = target
    }

    fun getTarget(file: Path): Path =
        if (file == source) {
            target
        } else {
            directoryTargets[file.parent]!!.resolveForeign(file.fileName)
        }
}
