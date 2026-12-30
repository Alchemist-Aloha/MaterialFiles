/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Test

class MpvPlaylistTest {
    @Test
    fun startsFromPositionAndWrapsAround() {
        assertEquals(
            "#EXTM3U\n#EXTINF:-1,b x\ncontent://b\n#EXTINF:-1,c\ncontent://c\n" +
                "#EXTINF:-1,a\ncontent://a\n",
            createM3u(
                listOf("a" to "content://a", "b\nx" to "content://b", "c" to "content://c"), 1
            )
        )
    }
}
