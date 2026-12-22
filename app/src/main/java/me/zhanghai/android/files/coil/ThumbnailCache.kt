/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.graphics.Bitmap
import android.os.Build
import coil.disk.DiskCache
import me.zhanghai.android.files.app.application
import java.io.ByteArrayOutputStream

/**
 * Persistent on-disk cache for thumbnails extracted from remote storages (SFTP/SMB/WebDAV),
 * preventing re-downloads across app restarts.
 */
object ThumbnailCache {
    private const val MAX_SIZE_BYTES = 128L * 1024L * 1024L
    private const val WEBP_QUALITY = 80

    val diskCache: DiskCache by lazy {
        DiskCache.Builder()
            .directory(application.cacheDir.resolve("thumbnails"))
            .maxSizeBytes(MAX_SIZE_BYTES)
            .build()
    }

    fun putBytes(key: String, bytes: ByteArray): Boolean {
        val editor = diskCache.openEditor(key) ?: return false
        return try {
            diskCache.fileSystem.write(editor.data) {
                write(bytes)
            }
            editor.commit()
            true
        } catch (_: Exception) {
            try {
                editor.abort()
            } catch (_: Exception) {
                // Ignored.
            }
            false
        }
    }

    fun compressBitmapToWebp(bitmap: Bitmap): ByteArray? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            && bitmap.config == Bitmap.Config.HARDWARE) {
            return null
        }
        return try {
            val out = ByteArrayOutputStream()
            @Suppress("DEPRECATION")
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
            if (bitmap.compress(format, WEBP_QUALITY, out)) out.toByteArray() else null
        } catch (_: Exception) {
            null
        }
    }
}
