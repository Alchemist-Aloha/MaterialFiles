/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.util.AttributeSet
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import androidx.drawerlayout.widget.DrawerLayout
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.MaterialShapeUtils
import com.google.android.material.shape.ShapeAppearanceModel
import me.zhanghai.android.files.util.dpToDimension
import me.zhanghai.android.files.util.isMaterial3Theme

class NavigationFrameLayout : FrameLayout {
    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    constructor(context: Context, attrs: AttributeSet?, @AttrRes defStyleAttr: Int) : super(
        context, attrs, defStyleAttr
    )

    constructor(
        context: Context,
        attrs: AttributeSet?,
        @AttrRes defStyleAttr: Int,
        @StyleRes defStyleRes: Int
    ) : super(context, attrs, defStyleAttr, defStyleRes)

    init {
        val background = background
        if (background is ColorDrawable) {
            this.background = MaterialShapeDrawable().apply {
                fillColor = ColorStateList.valueOf(background.color)
                initializeElevationOverlay(context)
                elevation = this@NavigationFrameLayout.elevation
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()

        MaterialShapeUtils.setParentAbsoluteElevation(this)
        if (parent is DrawerLayout && context.isMaterial3Theme) {
            val cornerSize = context.dpToDimension(16f)
            val isRtl = resources.configuration.layoutDirection == LAYOUT_DIRECTION_RTL
            (background as? MaterialShapeDrawable)?.shapeAppearanceModel =
                ShapeAppearanceModel.builder().apply {
                    if (isRtl) {
                        setTopLeftCornerSize(cornerSize)
                        setBottomLeftCornerSize(cornerSize)
                    } else {
                        setTopRightCornerSize(cornerSize)
                        setBottomRightCornerSize(cornerSize)
                    }
                }.build()
            clipToOutline = true
        }
    }

    override fun setElevation(elevation: Float) {
        super.setElevation(elevation)

        MaterialShapeUtils.setElevation(this, elevation)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets = insets
}
