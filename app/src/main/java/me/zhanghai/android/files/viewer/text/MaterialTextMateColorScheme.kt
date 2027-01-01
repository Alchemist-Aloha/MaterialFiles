/*
 * Copyright (c) 2027 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import me.zhanghai.android.files.util.getColorByAttr

class MaterialTextMateColorScheme(
    context: Context,
    themeRegistry: ThemeRegistry,
    themeModel: ThemeModel
) : TextMateColorScheme(themeRegistry, themeModel) {
    // Nullable because TextMateColorScheme's constructor calls applyDefault() before init runs.
    private var materialColors: MaterialColors? = null

    init {
        materialColors = MaterialColors.from(context)
        applyMaterialColors()
    }

    override fun applyDefault() {
        super.applyDefault()
        applyMaterialColors()
    }

    private fun applyMaterialColors() {
        val c = materialColors ?: return
        setColor(WHOLE_BACKGROUND, c.surface)
        setColor(LINE_NUMBER_BACKGROUND, c.surface)
        setColor(LINE_DIVIDER, Color.TRANSPARENT)
        setColor(TEXT_NORMAL, c.textPrimary)
        setColor(LINE_NUMBER, ColorUtils.setAlphaComponent(c.textSecondary, 0x99))
        setColor(LINE_NUMBER_CURRENT, c.textPrimary)
        setColor(CURRENT_LINE, ColorUtils.setAlphaComponent(c.onSurface, 0x10))
        setColor(SELECTION_INSERT, c.primary)
        setColor(SELECTION_HANDLE, c.primary)
        setColor(SELECTED_TEXT_BACKGROUND, c.highlight)
        setColor(MATCHED_TEXT_BACKGROUND, c.secondaryContainer)
        setColor(SCROLL_BAR_TRACK, Color.TRANSPARENT)
        setColor(SCROLL_BAR_THUMB, ColorUtils.setAlphaComponent(c.onSurface, 0x4D))
        setColor(SCROLL_BAR_THUMB_PRESSED, c.primary)
        setColor(TEXT_ACTION_WINDOW_BACKGROUND, c.surfaceContainerHigh)
        setColor(TEXT_ACTION_WINDOW_ICON_COLOR, c.onSurface)
        setColor(BLOCK_LINE, ColorUtils.setAlphaComponent(c.outlineVariant, 0x66))
        setColor(BLOCK_LINE_CURRENT, c.outlineVariant)
    }

    private class MaterialColors(
        val surface: Int,
        val onSurface: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val primary: Int,
        val highlight: Int,
        val surfaceContainerHigh: Int,
        val outlineVariant: Int,
        val secondaryContainer: Int
    ) {
        companion object {
            fun from(context: Context): MaterialColors = MaterialColors(
                surface = context.getColorByAttr(com.google.android.material.R.attr.colorSurface),
                onSurface = context.getColorByAttr(
                    com.google.android.material.R.attr.colorOnSurface
                ),
                textPrimary = context.getColorByAttr(android.R.attr.textColorPrimary),
                textSecondary = context.getColorByAttr(android.R.attr.textColorSecondary),
                primary = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary),
                highlight = context.getColorByAttr(android.R.attr.textColorHighlight),
                surfaceContainerHigh = context.getColorByAttr(
                    com.google.android.material.R.attr.colorSurfaceContainerHigh
                ),
                outlineVariant = context.getColorByAttr(
                    com.google.android.material.R.attr.colorOutlineVariant
                ),
                secondaryContainer = context.getColorByAttr(
                    com.google.android.material.R.attr.colorSecondaryContainer
                )
            )
        }
    }
}
