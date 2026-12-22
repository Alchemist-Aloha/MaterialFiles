/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java.nio.file.Path
import me.zhanghai.android.files.provider.linux.LinuxFileSystemProvider
import org.junit.Assert.assertEquals
import org.junit.Test

class TreeTargetsTest {
    private fun path(string: String): Path = LinuxFileSystemProvider.fileSystem.getPath(string)

    @Test
    fun putsFilesIntoRenamedDirectory() {
        val targets = TreeTargets(path("/a/source"), path("/b/source"))
        assertEquals(path("/b/source"), targets.getTarget(path("/a/source")))
        targets.onDirectoryCopied(path("/a/source"), path("/b/renamed"))
        assertEquals(path("/b/renamed/file"), targets.getTarget(path("/a/source/file")))
        assertEquals(path("/b/renamed/child"), targets.getTarget(path("/a/source/child")))
        targets.onDirectoryCopied(path("/a/source/child"), path("/b/renamed/child2"))
        assertEquals(path("/b/renamed/child2/file"), targets.getTarget(path("/a/source/child/file")))
    }
}
