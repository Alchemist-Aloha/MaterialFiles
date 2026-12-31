/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.SharedPreferences
import androidx.core.content.res.ResourcesCompat
import java.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.FileSortOptions
import me.zhanghai.android.files.filelist.FileViewType

object PathSettings {
    private const val NAME_SUFFIX = "path"

    val sharedPreferences: SharedPreferences
        get() = SettingLiveData.getSharedPreferences(NAME_SUFFIX)

    fun getFileListViewType(path: Path): SettingLiveData<FileViewType?> =
        getFileListViewType(path.toString())

    @Suppress("UNCHECKED_CAST")
    fun getFileListViewType(path: String): SettingLiveData<FileViewType?> =
        EnumSettingLiveData(
            NAME_SUFFIX, R.string.pref_key_file_list_view_type, path,
            ResourcesCompat.ID_NULL, FileViewType::class.java
        ) as SettingLiveData<FileViewType?>

    fun getFileListSortOptions(path: Path): SettingLiveData<FileSortOptions?> =
        getFileListSortOptions(path.toString())

    fun getFileListSortOptions(path: String): SettingLiveData<FileSortOptions?> =
        ParcelValueSettingLiveData(
            NAME_SUFFIX, R.string.pref_key_file_list_sort_options, path, null
        )
}
