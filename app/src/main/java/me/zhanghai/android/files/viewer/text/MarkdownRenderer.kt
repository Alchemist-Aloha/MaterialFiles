/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.commonmark.ext.github.GitHubExtensions
import org.commonmark.ext.heading.anchor.HeadingAnchorExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

object MarkdownRenderer {
    private val extensions = GitHubExtensions.create() + HeadingAnchorExtension.create()
    private val parser = Parser.builder().extensions(extensions).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions).build()

    /** Raw HTML is passed through, so the output must only be shown with JavaScript disabled. */
    fun renderToHtml(markdown: String): String = renderer.render(parser.parse(markdown))
}
