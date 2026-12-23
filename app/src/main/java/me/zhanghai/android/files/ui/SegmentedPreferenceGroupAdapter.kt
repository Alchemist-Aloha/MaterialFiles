/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.ViewGroup
import androidx.core.view.updateLayoutParams
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceViewHolder
import com.google.android.material.R as MaterialR
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.getColorStateListByAttr
import me.zhanghai.android.files.util.getDimensionPixelSize

/** @see <a href="https://m3.material.io/components/lists/specs">Segmented lists</a> */
@SuppressLint("RestrictedApi")
class SegmentedPreferenceGroupAdapter(
    preferenceGroup: PreferenceGroup
) : PreferenceGroupAdapter(preferenceGroup) {
    override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
        super.onBindViewHolder(holder, position)

        val itemView = holder.itemView
        val context = itemView.context
        val isItem = isItem(position)
        itemView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            val horizontalMargin = context.getDimensionPixelSize(R.dimen.screen_edge_margin)
            marginStart = horizontalMargin
            marginEnd = horizontalMargin
            bottomMargin = if (isItem) context.dpToDimensionPixelSize(2) else 0
        }
        if (!isItem) {
            return
        }
        val shapeAppearance = when (isItem(position - 1) to isItem(position + 1)) {
            false to false -> MaterialR.style.ShapeAppearance_Material3_ListItem_Single
            false to true -> MaterialR.style.ShapeAppearance_Material3_ListItem_First
            true to false -> MaterialR.style.ShapeAppearance_Material3_ListItem_Last
            else -> MaterialR.style.ShapeAppearance_Material3_ListItem_Middle
        }
        val shapeAppearanceModel =
            ShapeAppearanceModel.builder(context, shapeAppearance, 0).build()
        itemView.background = RippleDrawable(
            context.getColorStateListByAttr(androidx.appcompat.R.attr.colorControlHighlight),
            MaterialShapeDrawable(shapeAppearanceModel).apply {
                fillColor = ColorStateList.valueOf(
                    context.getColorByAttr(MaterialR.attr.colorSurfaceContainer)
                )
            },
            MaterialShapeDrawable(shapeAppearanceModel).apply {
                fillColor = ColorStateList.valueOf(Color.WHITE)
            }
        )
    }

    private fun isItem(position: Int): Boolean =
        position in 0..<itemCount && getItem(position) !is PreferenceCategory
}
