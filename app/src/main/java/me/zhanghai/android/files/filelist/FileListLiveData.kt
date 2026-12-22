/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.AsyncTask
import java8.nio.file.Path
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.sftp.isSftpPath
import me.zhanghai.android.files.provider.smb.isSmbPath
import me.zhanghai.android.files.util.CloseableLiveData
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.Stateful
import me.zhanghai.android.files.util.Success
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

class FileListLiveData(
    private val path: Path,
    cachedFileList: List<FileItem>? = null
) : CloseableLiveData<Stateful<List<FileItem>>>() {
    private var future: Future<Unit>? = null

    private val observer: PathObserver

    /** Whether there was a change that needs another load, once we are active and not loading. */
    private var isChanged = false

    /** Identifies the last load, so that the ones it replaced can no longer post anything. */
    @Volatile
    private var currentLoad: Any? = null

    @Volatile
    private var isFileListComplete = cachedFileList != null

    init {
        cachedFileList?.let { setValue(Loading(it)) }
        loadValue()
        observer = PathObserver(path) { onChangeObserved() }
    }

    fun loadValue() {
        future?.cancel(true)
        val load = Any()
        currentLoad = load
        isChanged = false
        var fileList = value?.value
        setValue(Loading(fileList))
        // Keep showing the previous files during a refresh.
        val showProgress = !isFileListComplete
        future = (AsyncTask.THREAD_POOL_EXECUTOR as ExecutorService).submit<Unit> {
            fun postIfCurrent(value: Stateful<List<FileItem>>) {
                if (currentLoad === load) {
                    postValue(value)
                }
            }
            try {
                loadDirectory(
                    path.newDirectoryStream(),
                    path.loadParallelism,
                    Path::loadFileItem, {
                        if (showProgress) {
                            fileList = it
                            postIfCurrent(Loading(it))
                        }
                    }
                ) {
                    if (currentLoad === load) {
                        isFileListComplete = true
                    }
                    postIfCurrent(Success(it))
                }
            } catch (e: Exception) {
                postIfCurrent(Failure(fileList, e))
            }
        }
    }

    private fun onChangeObserved() {
        isChanged = true
        maybeReloadValue()
    }

    override fun onActive() {
        maybeReloadValue()
    }

    override fun setValue(value: Stateful<List<FileItem>>) {
        super.setValue(value)

        maybeReloadValue()
    }

    private fun maybeReloadValue() {
        // Restarting an unfinished load upon every change might never let it finish.
        if (isChanged && hasActiveObservers() && value !is Loading) {
            loadValue()
        }
    }

    override fun close() {
        observer.close()
        currentLoad = null
        future?.cancel(true)
    }
}

/** Whether listing this directory is slow, but safe to do with concurrent requests. */
val Path.isPipelinedRemotePath: Boolean
    get() = isSftpPath || isSmbPath

/** The number of files to load at the same time. */
val Path.loadParallelism: Int
    get() = if (isPipelinedRemotePath) 8 else 1
