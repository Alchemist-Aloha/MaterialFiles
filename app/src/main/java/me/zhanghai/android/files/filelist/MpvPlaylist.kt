/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File
import java.nio.file.Path
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.Paths
import me.zhanghai.android.files.util.createViewIntent

const val MPV_ANDROID_PACKAGE_NAME = "is.xyz.mpv"
const val MPV_EX_PACKAGE_NAME = "app.marlboroadvance.mpvex"

/** mpv-android can only open multiple files as a playlist file, or by sharing which opens them all. */
fun createMpvAndroidPlaylistIntent(paths: List<Path>, position: Int, context: Context): Intent {
    val uris = paths.grantToPackage(MPV_ANDROID_PACKAGE_NAME, context)
    val names = paths.map { it.fileName.toString() }
    val file = File(context.cacheDir, "mpv.m3u")
    file.writeText(createM3u(names.zip(uris.map { it.toString() }), position))
    return Paths.get(file.path).fileProviderUri.createViewIntent("audio/x-mpegurl".asMimeType())
        .setPackage(MPV_ANDROID_PACKAGE_NAME)
}

fun createMpvExPlaylistExtras(paths: List<Path>, position: Int, context: Context): Intent =
    Intent()
        .putParcelableArrayListExtra(
            "playlist", paths.grantToPackage(MPV_EX_PACKAGE_NAME, context)
        )
        .putExtra("playlist_index", position)

// Intent flags would grant all the files to whichever app is opened, and with write access.
private fun List<Path>.grantToPackage(packageName: String, context: Context): ArrayList<Uri> =
    mapTo(ArrayList()) { path ->
        path.fileProviderUri.also {
            context.grantUriPermission(packageName, it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

/**
 * M3U has no start position, so start from the file at [position] and wrap around.
 *
 * @param entries pairs of title and URI
 */
internal fun createM3u(entries: List<Pair<String, String>>, position: Int): String =
    (entries.drop(position) + entries.take(position)).joinToString("", "#EXTM3U\n") {
        (title, uri) -> "#EXTINF:-1,${title.replace(Regex("[\r\n]"), " ")}\n$uri\n"
    }
