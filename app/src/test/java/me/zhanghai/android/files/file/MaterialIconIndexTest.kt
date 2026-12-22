/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MaterialIconIndexTest {
    private val directory = File("src/main/assets/material_icons")
    private val indexFile = File(directory, "index.txt")
    private val index = indexFile.bufferedReader().use { MaterialIconIndex(it) }

    @Test
    fun findsFileIcons() {
        assertEquals("kotlin", index.getFileIcon("Main.KT"))
        assertEquals("nodejs", index.getFileIcon("package.json"))
        assertEquals("json", index.getFileIcon("a.b.json"))
        assertEquals("typescript-def", index.getFileIcon("types.d.ts"))
        assertEquals("git", index.getFileIcon(".gitignore"))
        assertNull(index.getFileIcon("00001.mts"))
        assertNull(index.getFileIcon("no extension"))
        assertNull(index.getFileIcon("trailing."))
    }

    @Test
    fun findsDirectoryIcons() {
        assertEquals("folder-download", index.getDirectoryIcon("Download"))
        assertEquals("folder-git", index.getDirectoryIcon(".git"))
        assertEquals("folder-test", index.getDirectoryIcon("__tests__"))
        assertNull(index.getDirectoryIcon("My stuff"))
        assertNull(index.getDirectoryIcon("___"))
    }

    @Test
    fun everyIconHasAnAsset() {
        val icons = indexFile.readLines().map { it.split('\t')[1] } +
            MimeTypeIcon.entries.map { it.materialIcon }
        assertTrue(icons.all { File(directory, "$it.svg").isFile })
    }
}
