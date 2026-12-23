/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import androidx.annotation.Dimension
import androidx.appcompat.graphics.drawable.AnimatedStateListDrawableCompat
import me.zhanghai.android.files.util.asColor
import me.zhanghai.android.files.util.dpToDimension
import me.zhanghai.android.files.util.dpToDimensionPixelOffset
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.isMaterial3Theme
import me.zhanghai.android.files.util.shortAnimTime
import me.zhanghai.android.files.util.withModulatedAlpha

object CheckableItemBackground {
    // We need an <animated-selector> (AnimatedStateListDrawable) with an item drawable referencing
    // a ColorStateList that adds an alpha to our primary color, which is a theme attribute. We
    // currently don't have any compat handling for ColorStateList inside drawable on pre-23,
    // although AppCompatResources do have compat handling for inflating ColorStateList directly.
    // Note that the <selector>s used in Material Components are color resources, so they are
    // inflated as ColorStateList instead of StateListDrawable and don't have this problem.
    @SuppressLint("RestrictedApi")
    fun create(
        @Dimension(unit = Dimension.DP) horizontalInsetDp: Float,
        @Dimension(unit = Dimension.DP) verticalInsetDp: Float,
        @Dimension(unit = Dimension.DP) cornerSizeDp: Float,
        context: Context
    ): Drawable =
        AnimatedStateListDrawableCompat().apply {
            val shortAnimTime = context.shortAnimTime
            setEnterFadeDuration(shortAnimTime)
            setExitFadeDuration(shortAnimTime)
            val checkedDrawable = GradientDrawable().apply {
                cornerRadius = context.dpToDimension(cornerSizeDp)
                setColor(
                    if (context.isMaterial3Theme) {
                        context.getColorByAttr(
                            com.google.android.material.R.attr.colorSecondaryContainer
                        )
                    } else {
                        context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary).asColor()
                            .withModulatedAlpha(0.12f).value
                    }
                )
            }
            val horizontalInset = context.dpToDimensionPixelOffset(horizontalInsetDp)
            val verticalInset = context.dpToDimensionPixelOffset(verticalInsetDp)
            addState(
                intArrayOf(android.R.attr.state_checked),
                InsetDrawable(
                    checkedDrawable, horizontalInset, verticalInset, horizontalInset, verticalInset
                )
            )
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
}
