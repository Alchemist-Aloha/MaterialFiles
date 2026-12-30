/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownRendererTest {
    @Test
    fun rendersGitHubFlavoredMarkdown() {
        val html = MarkdownRenderer.renderToHtml(
            """
            # My heading

            - [x] ~~done~~ https://example.com

            | a | b |
            |---|---|
            | 1 | 2 |

            > [!NOTE]
            > Text
            """.trimIndent()
        )
        for (expected in listOf(
            "<h1 id=\"my-heading\">", "type=\"checkbox\"", "<del>done</del>",
            "<a href=\"https://example.com\">", "<td>1</td>", "markdown-alert-note"
        )) {
            assertTrue("$expected not in $html", expected in html)
        }
    }
}
