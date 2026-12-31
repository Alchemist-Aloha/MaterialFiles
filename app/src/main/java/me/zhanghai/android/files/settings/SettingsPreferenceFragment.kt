/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.os.Build
import android.os.Bundle
import android.os.Environment
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.IOException
import java.nio.file.Path
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.Paths
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAllBytes
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.custom.ThemeColor
import me.zhanghai.android.files.theme.night.NightMode
import me.zhanghai.android.files.theme.night.NightModeHelper
import me.zhanghai.android.files.ui.PreferenceFragmentCompat
import me.zhanghai.android.files.util.launchSafe
import me.zhanghai.android.files.util.showToast

class SettingsPreferenceFragment : PreferenceFragmentCompat() {
    private lateinit var localePreference: LocalePreference

    private val exportLauncher =
        registerForActivityResult(FileListActivity.CreateFileContract(), ::onExportFileResult)
    private val importLauncher =
        registerForActivityResult(FileListActivity.OpenFileContract(), ::onImportFileResult)

    override fun onCreatePreferencesFix(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.settings)

        localePreference = preferenceScreen.findPreference(getString(R.string.pref_key_locale))!!
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            localePreference.setApplicationLocalesPre33 = { locales ->
                val activity = requireActivity() as SettingsActivity
                activity.setApplicationLocalesPre33(locales)
            }
        }

        findPreference<Preference>(getString(R.string.pref_key_export_settings))!!
            .setOnPreferenceClickListener {
                val downloadDirectory = Paths.get(
                    @Suppress("DEPRECATION")
                    Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS
                    ).path
                )
                exportLauncher.launchSafe(
                    Triple(
                        "application/json".asMimeType(), "MFEX-settings-${LocalDate.now()}.json",
                        downloadDirectory
                    ), this
                )
                true
            }
        findPreference<Preference>(getString(R.string.pref_key_import_settings))!!
            .setOnPreferenceClickListener {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.settings_import_title)
                    .setMessage(R.string.settings_import_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        importLauncher.launchSafe(listOf(MimeType.ANY), this)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
    }

    private fun onExportFileResult(result: Path?) {
        result ?: return
        lifecycleScope.launch {
            try {
                val bytes = SettingsBackup.export().toByteArray()
                withContext(Dispatchers.IO) { result.newOutputStream().use { it.write(bytes) } }
                showToast(R.string.settings_export_success)
            } catch (e: IOException) {
                e.printStackTrace()
                showToast(e.toString())
            }
        }
    }

    private fun onImportFileResult(result: Path?) {
        result ?: return
        lifecycleScope.launch {
            val text = try {
                withContext(Dispatchers.IO) {
                    val size = result.size()
                    if (size > MAX_IMPORT_FILE_SIZE) {
                        throw IOException("Settings file size $size is too large")
                    }
                    String(result.readAllBytes())
                }
            } catch (e: IOException) {
                e.printStackTrace()
                showToast(e.toString())
                return@launch
            }
            val activity = requireActivity() as SettingsActivity
            try {
                SettingsBackup.import(text) { locales ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        AppCompatDelegate.setApplicationLocales(locales)
                    } else {
                        activity.setApplicationLocalesPre33(locales)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(R.string.settings_import_error)
                return@launch
            }
            showToast(R.string.settings_import_success)
            // Preferences on screen don't update themselves.
            activity.restart()
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val viewLifecycleOwner = viewLifecycleOwner
        // The following may end up passing the same lambda instance to the observer because it has
        // no capture, and result in an IllegalArgumentException "Cannot add the same observer with
        // different lifecycles" if activity is finished and instantly started again. To work around
        // this, always use an instance method reference.
        // https://stackoverflow.com/a/27524543
        //Settings.THEME_COLOR.observe(viewLifecycleOwner) { CustomThemeHelper.sync() }
        //Settings.NIGHT_MODE.observe(viewLifecycleOwner) { NightModeHelper.sync() }
        //Settings.BLACK_NIGHT_MODE.observe(viewLifecycleOwner) { CustomThemeHelper.sync() }
        Settings.THEME_COLOR.observe(viewLifecycleOwner, this::onThemeColorChanged)
        Settings.NIGHT_MODE.observe(viewLifecycleOwner, this::onNightModeChanged)
        Settings.BLACK_NIGHT_MODE.observe(viewLifecycleOwner, this::onBlackNightModeChanged)
    }

    private fun onThemeColorChanged(themeColor: ThemeColor) {
        CustomThemeHelper.sync()
    }

    private fun onNightModeChanged(nightMode: NightMode) {
        NightModeHelper.sync()
    }

    private fun onBlackNightModeChanged(blackNightMode: Boolean) {
        CustomThemeHelper.sync()
    }

    override fun onResume() {
        super.onResume()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Refresh locale preference summary because we aren't notified for an external change
            // between system default and the locale that's the current system default.
            localePreference.notifyChanged()
        }
    }

    companion object {
        private const val MAX_IMPORT_FILE_SIZE = 10 * 1024 * 1024L
    }
}
