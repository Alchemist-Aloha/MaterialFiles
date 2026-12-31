/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.os.Parcel
import android.os.Parcelable
import androidx.core.app.LocaleManagerCompat
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat
import java.nio.charset.Charset
import java.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.filelist.FileSortOptions
import me.zhanghai.android.files.navigation.BookmarkDirectory
import me.zhanghai.android.files.navigation.StandardDirectorySettings
import me.zhanghai.android.files.provider.webdav.client.AccessTokenAuthentication
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import me.zhanghai.android.files.storage.DeviceStorage
import me.zhanghai.android.files.storage.DocumentTree
import me.zhanghai.android.files.storage.ExternalStorageShortcut
import me.zhanghai.android.files.storage.FtpServer
import me.zhanghai.android.files.storage.SftpServer
import me.zhanghai.android.files.storage.SmbServer
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.WebDavServer
import me.zhanghai.android.files.util.asBase64
import me.zhanghai.android.files.util.readParcelable
import me.zhanghai.android.files.util.toBase64
import me.zhanghai.android.files.util.toByteArray
import me.zhanghai.android.files.util.use
import me.zhanghai.android.files.util.valueCompat
import org.json.JSONObject
import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication as SftpPasswordAuthentication
import me.zhanghai.android.files.provider.sftp.client.PublicKeyAuthentication as SftpPublicKeyAuthentication
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication as WebDavPasswordAuthentication

/** Exports and imports all settings, without any password, private key or access token. */
object SettingsBackup {
    // Increase this when the parcel format of any class in PARCELABLE_CLASSES changes.
    private const val VERSION = 1

    private const val KEY_VERSION = "version"
    private const val KEY_LOCALES = "locales"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_PATH_SETTINGS = "path_settings"

    // Everything in Settings except FTP_SERVER_PASSWORD.
    private val SETTINGS = listOf(
        Settings.STORAGES,
        Settings.FILE_LIST_DEFAULT_DIRECTORY,
        Settings.FILE_LIST_PERSISTENT_DRAWER_OPEN,
        Settings.FILE_LIST_SHOW_HIDDEN_FILES,
        Settings.FILE_LIST_VIEW_TYPE,
        Settings.FILE_LIST_SORT_OPTIONS,
        Settings.CREATE_ARCHIVE_TYPE,
        Settings.FTP_SERVER_ANONYMOUS_LOGIN,
        Settings.FTP_SERVER_USERNAME,
        Settings.FTP_SERVER_PORT,
        Settings.FTP_SERVER_HOME_DIRECTORY,
        Settings.FTP_SERVER_WRITABLE,
        Settings.THEME_COLOR,
        Settings.NIGHT_MODE,
        Settings.BLACK_NIGHT_MODE,
        Settings.FILE_LIST_ANIMATION,
        Settings.FILE_LIST_HIDE_TOOLBAR_ON_SCROLL,
        Settings.FILE_NAME_ELLIPSIZE,
        Settings.STANDARD_DIRECTORY_SETTINGS,
        Settings.BOOKMARK_DIRECTORIES,
        Settings.ROOT_STRATEGY,
        Settings.ARCHIVE_FILE_NAME_ENCODING,
        Settings.OPEN_APK_DEFAULT_ACTION,
        Settings.SHOW_PDF_THUMBNAIL_PRE_28,
        Settings.READ_REMOTE_FILES_FOR_THUMBNAIL
    )

    private val PARCELABLE_CLASSES = mapOf<SettingLiveData<*>, Class<*>>(
        Settings.STORAGES to Storage::class.java,
        Settings.FILE_LIST_DEFAULT_DIRECTORY to Path::class.java,
        Settings.FILE_LIST_SORT_OPTIONS to FileSortOptions::class.java,
        Settings.FTP_SERVER_HOME_DIRECTORY to Path::class.java,
        Settings.STANDARD_DIRECTORY_SETTINGS to StandardDirectorySettings::class.java,
        Settings.BOOKMARK_DIRECTORIES to BookmarkDirectory::class.java
    )

    fun export(): String {
        val settings = JSONObject()
        for (setting in SETTINGS) {
            settings.put(setting.key, encode(setting, setting.valueCompat!!))
        }
        val pathSettings = JSONObject()
        for (key in PathSettings.sharedPreferences.all.keys) {
            val setting = getPathSetting(key) ?: continue
            val value = setting.value ?: continue
            pathSettings.put(key, encode(setting, value))
        }
        return JSONObject()
            .put(KEY_VERSION, VERSION)
            .put(
                KEY_LOCALES, LocaleManagerCompat.getApplicationLocales(application).toLanguageTags()
            )
            .put(KEY_SETTINGS, settings)
            .put(KEY_PATH_SETTINGS, pathSettings)
            .toString(2)
    }

    /**
     * Replaces all settings, or throws without changing anything if [text] is invalid.
     */
    fun import(text: String, setApplicationLocales: (LocaleListCompat) -> Unit) {
        val json = JSONObject(text)
        val version = json.getInt(KEY_VERSION)
        require(version == VERSION) { "Unsupported version $version" }
        val locales = LocaleListCompat.forLanguageTags(json.getString(KEY_LOCALES))
        val settings = json.getJSONObject(KEY_SETTINGS)
        val values = SETTINGS.filter { settings.has(it.key) }
            .map { it to decode(it, settings, it.key) }
        val pathSettings = json.getJSONObject(KEY_PATH_SETTINGS)
        val pathValues = pathSettings.keys().asSequence().toList().mapNotNull { key ->
            getPathSetting(key)?.let { it to decode(it, pathSettings, key) }
        }

        if (locales != LocaleManagerCompat.getApplicationLocales(application)) {
            setApplicationLocales(locales)
        }
        val pathSharedPreferences = PathSettings.sharedPreferences
        // clear() doesn't notify listeners about each key.
        pathSharedPreferences.edit { pathSharedPreferences.all.keys.forEach { remove(it) } }
        for ((setting, value) in values + pathValues) {
            @Suppress("UNCHECKED_CAST")
            (setting as SettingLiveData<Any>).putValue(value)
        }
        Settings.FTP_SERVER_PASSWORD.putValue("")
    }

    private fun getPathSetting(key: String): SettingLiveData<*>? {
        val viewTypePrefix = "${application.getString(R.string.pref_key_file_list_view_type)}_"
        val sortOptionsPrefix =
            "${application.getString(R.string.pref_key_file_list_sort_options)}_"
        return when {
            key.startsWith(viewTypePrefix) ->
                PathSettings.getFileListViewType(key.removePrefix(viewTypePrefix))
            key.startsWith(sortOptionsPrefix) ->
                PathSettings.getFileListSortOptions(key.removePrefix(sortOptionsPrefix))
            else -> null
        }
    }

    private fun encode(setting: SettingLiveData<*>, value: Any): Any =
        when (setting) {
            Settings.STORAGES ->
                encodeParcelables(Settings.STORAGES.valueCompat.map { it.withoutSecrets() })
            is ParcelValueSettingLiveData ->
                encodeParcelables(value as? List<*> ?: listOf(value))
            is EnumSettingLiveData -> (value as Enum<*>).name
            is ResourceIdSettingLiveData ->
                application.resources.getResourceEntryName(value as Int)
            else -> value
        }

    private fun decode(setting: SettingLiveData<*>, json: JSONObject, key: String): Any =
        when (setting) {
            Settings.STORAGES ->
                decodeParcelables(json.getString(key), Storage::class.java)
                    .map { (it as Storage).withoutSecrets() }
            Settings.ARCHIVE_FILE_NAME_ENCODING -> Charset.forName(json.getString(key)).name()
            is ParcelValueSettingLiveData -> {
                val values = decodeParcelables(
                    json.getString(key),
                    // The only path setting with a parcelable is sort options.
                    PARCELABLE_CLASSES[setting] ?: FileSortOptions::class.java
                )
                if (setting.value is List<*>) values else values.single()
            }
            is EnumSettingLiveData -> {
                val name = json.getString(key)
                setting.enumValues.first { it!!.name == name }!!
            }
            is ResourceIdSettingLiveData ->
                application.resources
                    .getIdentifier(json.getString(key), "id", application.packageName)
                    .also { require(it != 0) }
            is BooleanSettingLiveData -> json.getBoolean(key)
            is IntegerSettingLiveData -> json.getInt(key)
            is StringSettingLiveData -> json.getString(key)
            else -> throw AssertionError(setting)
        }

    // Settings are stored with Parcel.writeValue(), but its format is different since Android 13,
    // and Parcel.readValue() on a file from elsewhere can create any Serializable.
    private fun encodeParcelables(values: List<*>): String =
        Parcel.obtain().use { parcel ->
            values.forEach { parcel.writeParcelable(it as Parcelable, 0) }
            parcel.marshall()
        }.toBase64().value

    private fun decodeParcelables(value: String, elementClass: Class<*>): List<Any> {
        val bytes = value.asBase64().toByteArray()
        return Parcel.obtain().use { parcel ->
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            buildList {
                while (parcel.dataAvail() > 0) {
                    add(elementClass.cast(parcel.readParcelable<Parcelable>()!!)!!)
                }
            }
        }
    }
}

internal fun Storage.withoutSecrets(): Storage =
    when (this) {
        is FtpServer -> FtpServer(id, customName, authority, "", relativePath)
        is SftpServer -> {
            val authentication = when (authentication) {
                is SftpPasswordAuthentication -> SftpPasswordAuthentication("")
                is SftpPublicKeyAuthentication -> SftpPublicKeyAuthentication("", null)
            }
            SftpServer(id, customName, authority, authentication, relativePath)
        }
        is SmbServer -> SmbServer(id, customName, authority, "", relativePath)
        is WebDavServer -> {
            val authentication = when (authentication) {
                is NoneAuthentication -> NoneAuthentication
                is WebDavPasswordAuthentication -> WebDavPasswordAuthentication("")
                is AccessTokenAuthentication -> AccessTokenAuthentication("")
            }
            WebDavServer(id, customName, authority, authentication, relativePath)
        }
        is DeviceStorage, is DocumentTree, is ExternalStorageShortcut -> this
        // Fail instead of leaking the secrets of a new storage type.
        else -> throw AssertionError(this)
    }
