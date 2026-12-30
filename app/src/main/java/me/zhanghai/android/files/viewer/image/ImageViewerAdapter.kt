/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import coil.size.Size
import com.github.chrisbanes.photoview.PhotoView
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.DefaultOnImageEventListener
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import me.zhanghai.android.files.R
import me.zhanghai.android.files.coil.OriginalImageCache
import me.zhanghai.android.files.coil.cacheOriginal
import me.zhanghai.android.files.coil.getImageCacheKey
import me.zhanghai.android.files.databinding.ImageViewerItemBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.common.AndroidFileTypeDetector
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.fadeOutUnsafe
import me.zhanghai.android.files.util.layoutInflater
import kotlin.math.max

@OptIn(ExperimentalCoilApi::class)
class ImageViewerAdapter(
    private val lifecycleOwner: LifecycleOwner,
    private val listener: (View) -> Unit
) : SimpleAdapter<Path, ImageViewerAdapter.ViewHolder>() {
    private val loadJobs = mutableSetOf<Job>()

    private var preloadJob: Job? = null

    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long = getItem(position).hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ImageViewerItemBinding.inflate(parent.context.layoutInflater, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val path = getItem(position)
        val binding = holder.binding
        binding.image.setOnPhotoTapListener { view, _, _ -> listener(view) }
        binding.largeImage.setOnClickListener(listener)
        binding.errorText.setOnClickListener { load(holder, path) }
        load(holder, path)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)

        reset(holder)
    }

    private fun reset(holder: ViewHolder) {
        holder.loadJob?.cancel()
        holder.loadJob = null
        holder.loadOriginalJob?.cancel()
        holder.loadOriginalJob = null
        val binding = holder.binding
        binding.image.setOnScaleChangeListener(null)
        binding.image.setImageDrawable(null)
        binding.image.isVisible = false
        binding.largeImage.recycle()
        binding.largeImage.isVisible = false
        holder.largeImageSnapshot?.close()
        holder.largeImageSnapshot = null
    }

    private fun load(holder: ViewHolder, path: Path) {
        reset(holder)
        val binding = holder.binding
        binding.progress.fadeInUnsafe(true)
        binding.errorText.fadeOutUnsafe()
        val job = lifecycleOwner.lifecycleScope.launch {
            try {
                loadImage(holder, path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showError(binding, e)
            }
        }
        holder.loadJob = job
        loadJobs += job
        job.invokeOnCompletion { loadJobs -= job }
    }

    private suspend fun loadImage(holder: ViewHolder, path: Path) {
        val binding = holder.binding
        val context = binding.root.context
        val attributes = withContext(Dispatchers.IO) {
            path.readAttributes(BasicFileAttributes::class.java)
        }
        // Show what the file list or preloading has loaded, however small it is.
        val cachedBitmap = context.imageLoader.memoryCache
            ?.get(MemoryCache.Key(getImageCacheKey(path, attributes)))?.bitmap
        if (cachedBitmap != null) {
            binding.image.setImageDrawable(cachedBitmap.toDrawable(context.resources))
            binding.image.animate().cancel()
            binding.image.alpha = 1f
            binding.image.isVisible = true
            binding.progress.fadeOutUnsafe()
        }
        val imageInfo = withContext(Dispatchers.IO) { loadImageInfo(path, attributes) }
        if (imageInfo.shouldUseLargeImageView) {
            loadLargeImage(holder, path, attributes)
            return
        }
        val drawable = context.imageLoader.execute(createRequest(path, attributes, context))
            .getDrawableOrThrow()
        binding.image.setDrawableKeepingZoom(drawable)
        binding.progress.fadeOutUnsafe()
        if (cachedBitmap == null) {
            binding.image.fadeInUnsafe(true)
        }
        val isSampled = imageInfo.width.toLong() * imageInfo.height >
            drawable.intrinsicWidth.toLong() * drawable.intrinsicHeight
        if (isSampled) {
            binding.image.setOnScaleChangeListener { scaleFactor, _, _ ->
                if (scaleFactor > 1 && holder.loadOriginalJob == null) {
                    holder.loadOriginalJob = lifecycleOwner.lifecycleScope.launch {
                        loadOriginalImage(binding, path, attributes)
                    }
                }
            }
        }
    }

    private suspend fun loadOriginalImage(
        binding: ImageViewerItemBinding,
        path: Path,
        attributes: BasicFileAttributes
    ) {
        val context = binding.root.context
        val request = createRequest(path, attributes, context).newBuilder()
            .size(Size.ORIGINAL)
            // This would replace the one for the screen, and evict the others.
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
        when (val result = context.imageLoader.execute(request)) {
            is SuccessResult -> {
                binding.image.setDrawableKeepingZoom(result.drawable)
            }
            // The one for the screen is still there, e.g. when there isn't enough memory.
            is ErrorResult -> result.throwable.printStackTrace()
        }
    }

    private fun PhotoView.setDrawableKeepingZoom(drawable: Drawable) {
        // This is relative to fitting the image to the view, so the size of image doesn't matter.
        val matrix = Matrix().also { getSuppMatrix(it) }
        setImageDrawable(drawable)
        setSuppMatrix(matrix)
        (drawable as? Animatable)?.start()
    }

    /**
     * Loads the images around [position] in advance, after what the pager itself has requested i.e.
     * the ones next to it.
     */
    fun preload(position: Int, context: Context) {
        preloadJob?.cancel()
        preloadJob = lifecycleOwner.lifecycleScope.launch {
            // Let the pager bind its pages first.
            yield()
            loadJobs.toList().joinAll()
            for (offset in PRELOAD_OFFSETS) {
                val path = (position + offset).takeIf { it in 0..<itemCount }?.let { getItem(it) }
                    ?: continue
                try {
                    val attributes = withContext(Dispatchers.IO) {
                        path.readAttributes(BasicFileAttributes::class.java)
                    }
                    val imageInfo = withContext(Dispatchers.IO) { loadImageInfo(path, attributes) }
                    if (!imageInfo.shouldUseLargeImageView) {
                        context.imageLoader.execute(createRequest(path, attributes, context))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // This will be shown if the user goes there.
                    e.printStackTrace()
                }
            }
        }
    }

    private suspend fun loadImageInfo(path: Path, attributes: BasicFileAttributes): ImageInfo {
        val mimeType = AndroidFileTypeDetector.getMimeType(path, attributes).asMimeType()
        val bitmapOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val snapshot = OriginalImageCache.open(path, attributes)
        if (snapshot != null) {
            snapshot.use { BitmapFactory.decodeFile(it.data.toString(), bitmapOptions) }
        } else {
            path.newInputStream().use { BitmapFactory.decodeStream(it, null, bitmapOptions) }
        }
        return ImageInfo(
            bitmapOptions.outWidth, bitmapOptions.outHeight,
            bitmapOptions.outMimeType?.asMimeTypeOrNull() ?: mimeType
        )
    }

    private fun createRequest(
        path: Path,
        attributes: BasicFileAttributes,
        context: Context
    ): ImageRequest {
        val displayMetrics = context.resources.displayMetrics
        return ImageRequest.Builder(context)
            .data(path to attributes)
            .cacheOriginal()
            .size(displayMetrics.widthPixels, displayMetrics.heightPixels)
            .scale(Scale.FIT)
            .precision(Precision.INEXACT)
            .build()
    }

    private fun ImageResult.getDrawableOrThrow(): Drawable =
        when (this) {
            is SuccessResult -> drawable
            is ErrorResult -> throw throwable
        }

    private suspend fun loadLargeImage(
        holder: ViewHolder,
        path: Path,
        attributes: BasicFileAttributes
    ) {
        val snapshot = withContext(Dispatchers.IO) { OriginalImageCache.open(path, attributes) }
        holder.largeImageSnapshot = snapshot
        val binding = holder.binding
        binding.largeImage.apply {
            setDoubleTapZoomDuration(300)
            orientation = SubsamplingScaleImageView.ORIENTATION_USE_EXIF
            // Otherwise OnImageEventListener.onReady() is never called.
            isVisible = true
            alpha = 0f
            setOnImageEventListener(object : DefaultOnImageEventListener() {
                override fun onReady() {
                    setDoubleTapZoomScale(binding.largeImage.cropScale)
                    binding.progress.fadeOutUnsafe()
                    binding.image.isVisible = false
                    binding.largeImage.fadeInUnsafe(true)
                }

                override fun onImageLoadError(e: Exception) {
                    e.printStackTrace()
                    showError(binding, e)
                }
            })
            val uri = snapshot?.data?.toFile()?.toUri() ?: path.fileProviderUri
            setImageRestoringSavedState(ImageSource.uri(uri))
        }
    }

    private val ImageInfo.shouldUseLargeImageView: Boolean
        get() {
            // See BitmapFactory.cpp encodedFormatToString()
            if (mimeType == MimeType.IMAGE_GIF) {
                return false
            }
            if (width <= 0 || height <= 0) {
                return false
            }
            // 4 bytes per pixel for ARGB_8888.
            if (width.toLong() * height * 4 > MAX_BITMAP_SIZE) {
                return true
            }
            if (width > 2048 || height > 2048) {
                val ratio = width.toFloat() / height
                if (ratio < 0.5 || ratio > 2) {
                    return true
                }
            }
            return false
        }

    private val SubsamplingScaleImageView.cropScale: Float
        get() {
            val viewWidth = (width - paddingLeft - paddingRight)
            val viewHeight = (height - paddingTop - paddingBottom)
            val orientation = appliedOrientation
            val rotated90Or270 = orientation == SubsamplingScaleImageView.ORIENTATION_90
                || orientation == SubsamplingScaleImageView.ORIENTATION_270
            val imageWidth = if (rotated90Or270) sHeight else sWidth
            val imageHeight = if (rotated90Or270) sWidth else sHeight
            return max(viewWidth.toFloat() / imageWidth, viewHeight.toFloat() / imageHeight)
        }

    private fun showError(binding: ImageViewerItemBinding, throwable: Throwable) {
        binding.progress.fadeOutUnsafe()
        val retry = binding.errorText.context.getString(R.string.retry)
        binding.errorText.text = "$throwable\n\n$retry"
        binding.errorText.fadeInUnsafe(true)
        binding.image.isVisible = false
        binding.largeImage.isVisible = false
    }

    companion object {
        // @see android.graphics.RecordingCanvas#MAX_BITMAP_SIZE
        private const val MAX_BITMAP_SIZE = 100 * 1024 * 1024

        private val PRELOAD_OFFSETS = intArrayOf(2, -2, 3)
    }

    class ViewHolder(val binding: ImageViewerItemBinding) : RecyclerView.ViewHolder(binding.root) {
        var loadJob: Job? = null
        var loadOriginalJob: Job? = null
        var largeImageSnapshot: DiskCache.Snapshot? = null
    }

    private class ImageInfo(
        val width: Int,
        val height: Int,
        val mimeType: MimeType
    )
}
