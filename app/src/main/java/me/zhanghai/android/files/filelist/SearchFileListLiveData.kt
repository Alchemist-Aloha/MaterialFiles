/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.AsyncTask
import android.os.Handler
import android.os.Looper
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.common.search
import me.zhanghai.android.files.util.CloseableLiveData
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.Stateful
import me.zhanghai.android.files.util.Success
import me.zhanghai.android.files.util.valueCompat
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

class SearchFileListLiveData(
    private val path: Path,
    private val query: String
) : CloseableLiveData<Stateful<List<FileItem>>>() {
    private var future: Future<Unit>? = null

    /** Whether files may have been deleted or moved since they were found. */
    private var isChanged = false

    private val handler = Handler(Looper.getMainLooper())
    private val jobFinishedListener: () -> Unit = {
        handler.post {
            isChanged = true
            maybeReloadFiles()
        }
    }

    init {
        loadValue()
        FileJobService.jobFinishedListeners.add(jobFinishedListener)
    }

    fun loadValue() {
        future?.cancel(true)
        setValue(Loading(emptyList()))
        future = (AsyncTask.THREAD_POOL_EXECUTOR as ExecutorService).submit<Unit> {
            val fileList = mutableListOf<FileItem>()
            val executor = Executors.newFixedThreadPool(path.loadParallelism)
            try {
                path.search(query, INTERVAL_MILLIS) { paths: List<Path> ->
                    val futures = paths.map { path ->
                        executor.submit<FileItem?> {
                            try {
                                path.loadFileItem()
                            } catch (e: IOException) {
                                e.printStackTrace()
                                // TODO: Support file without information.
                                null
                            }
                        }
                    }
                    try {
                        futures.mapNotNullTo(fileList) { it.get() }
                    } finally {
                        futures.forEach { it.cancel(false) }
                    }
                    postValue(Loading(fileList.toList()))
                }
                postValue(Success(fileList))
            } catch (e: Exception) {
                // TODO: Retrieval of previous value is racy.
                postValue(Failure(valueCompat.value, e))
            } finally {
                executor.shutdown()
            }
        }
    }

    override fun setValue(value: Stateful<List<FileItem>>) {
        super.setValue(value)

        maybeReloadFiles()
    }

    // Searching again could take long, so only update the files already found.
    private fun maybeReloadFiles() {
        val value = value
        if (!isChanged || value !is Success) {
            return
        }
        isChanged = false
        future?.cancel(true)
        future = (AsyncTask.THREAD_POOL_EXECUTOR as ExecutorService).submit<Unit> {
            val fileList = reloadExisting(value.value, path.loadParallelism) {
                it.path.loadFileItem()
            }
            postValue(Success(fileList))
        }
    }

    override fun close() {
        FileJobService.jobFinishedListeners.remove(jobFinishedListener)
        handler.removeCallbacksAndMessages(null)
        future?.cancel(true)
    }

    companion object {
        private const val INTERVAL_MILLIS = 500L
    }
}

/** Loads [items] again in the same order, without the ones that no longer exist. */
internal fun <T : Any> reloadExisting(items: List<T>, parallelism: Int, load: (T) -> T): List<T> {
    val executor = Executors.newFixedThreadPool(parallelism)
    val futures = items.map { item ->
        executor.submit<T?> {
            try {
                load(item)
            } catch (e: NoSuchFileException) {
                null
            } catch (e: IOException) {
                e.printStackTrace()
                item
            }
        }
    }
    try {
        return futures.mapNotNull { it.get() }
    } finally {
        futures.forEach { it.cancel(false) }
        executor.shutdown()
    }
}
