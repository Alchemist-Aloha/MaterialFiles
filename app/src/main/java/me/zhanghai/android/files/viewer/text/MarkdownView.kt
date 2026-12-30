/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.file.isImage
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.ui.toCssColor
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.startActivitySafe
import java.nio.charset.StandardCharsets

/**
 * Shows rendered Markdown. Documents are untrusted, so JavaScript stays disabled and nothing is
 * loaded except images on the same file system as the document.
 */
@SuppressLint("ViewConstructor")
class MarkdownView(
    context: Context,
    private val file: Path,
    private val onRendererGone: () -> Unit
) : WebView(context) {
    private var markdown: String? = null

    init {
        setBackgroundColor(Color.TRANSPARENT)
        settings.apply {
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
        }
        webViewClient = Client()
    }

    suspend fun setMarkdown(markdown: String) {
        // Keep the scroll position if nothing changed.
        if (this.markdown == markdown) {
            return
        }
        val body = withContext(Dispatchers.Default) { MarkdownRenderer.renderToHtml(markdown) }
        val html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>${createStyle()}" +
            "</style></head><body dir=\"auto\">$body</body></html>"
        // The path is part of the base URL so that relative image URLs resolve against it.
        val baseUrl = Uri.Builder().scheme("https").authority(HOST).path(file.toString()).build()
            .toString()
        loadDataWithBaseURL(baseUrl, html, "text/html", StandardCharsets.UTF_8.name(), null)
        this.markdown = markdown
    }

    private fun createStyle(): String {
        val textColor = context.getColorByAttr(android.R.attr.textColorPrimary).toCssColor()
        val secondaryTextColor =
            context.getColorByAttr(android.R.attr.textColorSecondary).toCssColor()
        val linkColor = context.getColorByAttr(android.R.attr.textColorLink).toCssColor()
        val highlightColor = context.getColorByAttr(android.R.attr.textColorHighlight).toCssColor()
        return """
            ::selection { background: $highlightColor; }
            body {
                color: $textColor;
                line-height: 1.5;
                margin: 16px;
                overflow-wrap: break-word;
                -webkit-tap-highlight-color: $highlightColor;
            }
            body > :first-child { margin-top: 0; }
            h1, h2, h3, h4, h5, h6 { line-height: 1.25; margin: 24px 0 12px; }
            a { color: $linkColor; }
            img { max-width: 100%; }
            code, pre { background: color-mix(in srgb, $textColor 8%, transparent); }
            code { border-radius: 4px; font-size: 0.875em; padding: 2px 4px; }
            pre { border-radius: 8px; overflow-x: auto; padding: 12px; }
            pre code { background: none; padding: 0; }
            blockquote, .markdown-alert {
                border-inline-start: 4px solid $secondaryTextColor;
                margin: 16px 0;
                padding: 0 16px;
            }
            blockquote { color: $secondaryTextColor; }
            .markdown-alert { border-color: $linkColor; }
            .markdown-alert-title { font-weight: bold; }
            table { border-collapse: collapse; display: block; overflow-x: auto; }
            th, td {
                border: 1px solid color-mix(in srgb, $textColor 24%, transparent);
                padding: 6px 12px;
            }
            hr {
                border: 0;
                border-top: 1px solid color-mix(in srgb, $textColor 24%, transparent);
            }
            ul, ol { padding-inline-start: 24px; }
        """.trimIndent()
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (request.hasGesture() && url.host != HOST
                && url.scheme in listOf("http", "https", "mailto")) {
                context.startActivitySafe(url.createViewIntent())
            }
            return true
        }

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            val url = request.url
            // The document itself is also loaded as a data URL.
            if (url.scheme == "data") {
                return null
            }
            val path = url.path
            if (url.host == HOST && path != null) {
                val mimeType = MimeType.guessFromPath(path)
                if (mimeType.isImage) {
                    try {
                        return WebResourceResponse(
                            mimeType.value, null, file.resolveSibling(path).newInputStream()
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
            return WebResourceResponse(null, null, null)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // The default is to kill the app, which would lose unsaved changes.
            onRendererGone()
            return true
        }
    }

    companion object {
        private const val HOST = "markdown.invalid"
    }
}
