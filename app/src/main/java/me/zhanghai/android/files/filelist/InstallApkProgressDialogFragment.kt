/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.InstallApkProgressDialogBinding
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.filejob.FileJobProgress
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show

class InstallApkProgressDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private lateinit var binding: InstallApkProgressDialogBinding

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        binding = InstallApkProgressDialogBinding.inflate(context.layoutInflater)
        binding.sizeText.setText(R.string.file_install_apk_preparing)
        binding.percentageText.text = ""
        val titleRes = if (args.isArchive) {
            R.string.file_install_apk_extracting_title_format
        } else {
            R.string.file_install_apk_downloading_title_format
        }
        val dialog = MaterialAlertDialogBuilder(context, theme)
            .setTitle(getString(titleRes, args.fileName))
            .setView(binding.root)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                FileJobService.cancelJob(args.jobId)
            }
            .setNeutralButton(R.string.hide, null)
            .create()
            .apply { setCanceledOnTouchOutside(false) }
        FileJobService.observeJobProgress(args.jobId).observe(this, ::onProgressChanged)
        return dialog
    }

    private fun onProgressChanged(progress: FileJobProgress) {
        if (progress.isFinished) {
            dismissAllowingStateLoss()
            return
        }
        if (progress.totalSize <= 0L) {
            return
        }
        val context = requireContext()
        val clampedTransferred = progress.transferredSize.coerceIn(0L, progress.totalSize)
        val permille = ((clampedTransferred * 1000L) / progress.totalSize).toInt().coerceIn(0, 1000)
        val percent = ((clampedTransferred * 100L) / progress.totalSize).toInt().coerceIn(0, 100)
        binding.progress.setProgressCompat(permille, true)
        val transferredText = clampedTransferred.asFileSize().formatHumanReadable(context)
        val totalText = progress.totalSize.asFileSize().formatHumanReadable(context)
        binding.sizeText.text = if (progress.bytesPerSecond > 0L) {
            val speedText = progress.bytesPerSecond.asFileSize().formatHumanReadable(context)
            getString(
                R.string.file_install_apk_progress_speed_format, transferredText, totalText,
                speedText
            )
        } else {
            getString(
                R.string.file_job_transfer_size_notification_text_one_format, transferredText,
                totalText
            )
        }
        binding.percentageText.text = getString(
            R.string.file_install_apk_progress_percentage_format, percent
        )
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        FileJobService.cancelJob(args.jobId)
    }

    companion object {
        fun show(jobId: Int, path: Path, fragment: Fragment) {
            InstallApkProgressDialogFragment()
                .putArgs(Args(jobId, path.name, path.isArchivePath))
                .show(fragment)
        }
    }

    @Parcelize
    class Args(
        val jobId: Int,
        val fileName: String,
        val isArchive: Boolean
    ) : ParcelableArgs
}
