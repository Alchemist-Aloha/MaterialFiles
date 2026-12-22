/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LicenseNoticeTest {
    /** Parsing throws if a notice lacks a field or uses a license whose text we don't have. */
    @Test
    fun parsesBundledLicenses() {
        val notices = File("src/main/res/raw/licenses.xml").inputStream()
            .use { LicenseNotice.parseAll(it) }
        assertEquals("Material Files", notices.first().name)
        assertTrue(notices.all { it.name.isNotEmpty() && it.copyright.isNotEmpty() })
        assertTrue(notices.all { it.url.startsWith("http") })
    }
}
