/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.animation.ArgbEvaluator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.RectF
import android.graphics.drawable.RotateDrawable
import android.os.Parcelable
import android.util.AttributeSet
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.view.children
import androidx.core.view.isInvisible
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.motion.MotionUtils
import com.google.android.material.shape.ShapeAppearanceModel
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.ParcelableState
import me.zhanghai.android.files.util.getColorByAttr

/** @see <a href="https://m3.material.io/components/fab-menu/specs">FAB menu</a> */
class FabMenuLayout(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private lateinit var itemsLayout: ViewGroup
    private lateinit var fab: FloatingActionButton
    private lateinit var springAnimation: SpringAnimation

    private val argbEvaluator = ArgbEvaluator()
    private val openContainerColor = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
    private val openIconColor =
        context.getColorByAttr(com.google.android.material.R.attr.colorOnPrimary)
    private var closedContainerColor = 0
    private var closedIconColor = 0
    private lateinit var closedShapeAppearanceModel: ShapeAppearanceModel
    private var progress = 0f

    val onBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            isOpen = false
        }
    }

    var isOpen = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            onBackPressedCallback.isEnabled = value
            // Close when tapping outside, but let touches through when closed.
            if (value) {
                setOnClickListener { isOpen = false }
            } else {
                setOnClickListener(null)
                isClickable = false
            }
            fab.contentDescription =
                context.getString(if (value) R.string.close else R.string.file_list_action_create)
            springAnimation.animateToFinalPosition(if (value) 1f else 0f)
        }

    init {
        // The layout itself isn't a meaningful target for keyboard or accessibility.
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onFinishInflate() {
        super.onFinishInflate()

        itemsLayout = findViewById(R.id.fabMenuItemsLayout)
        fab = findViewById(R.id.fabMenuButton)
        closedContainerColor = fab.backgroundTintList!!.enabledColor
        closedIconColor = fab.imageTintList!!.enabledColor
        closedShapeAppearanceModel = fab.shapeAppearanceModel!!
        fab.setImageDrawable(RotateDrawable().apply {
            drawable = fab.drawable
            toDegrees = 135f
        })
        fab.setOnClickListener { isOpen = !isOpen }
        for (button in itemsLayout.children) {
            button as MaterialButton
            button.backgroundTintList = ColorStateList.valueOf(closedContainerColor)
            button.iconTint = ColorStateList.valueOf(closedIconColor)
            button.setTextColor(closedIconColor)
        }
        springAnimation = SpringAnimation(FloatValueHolder(0f)).apply {
            spring = MotionUtils.resolveThemeSpringForce(
                context, com.google.android.material.R.attr.motionSpringFastSpatial,
                com.google.android.material.R.style.Motion_Material3_Spring_Expressive_Fast_Spatial
            )
            minimumVisibleChange = 0.002f
            addUpdateListener { _, value, _ -> updateProgress(value) }
        }
    }

    // The default color of a Material color state list is the one for the disabled state.
    private val ColorStateList.enabledColor: Int
        get() = getColorForState(ENABLED_STATE_SET, defaultColor)

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)

        // The spring may have finished before we know the size, e.g. when animations are disabled.
        if (changed) {
            updateProgress(progress)
        }
    }

    private fun updateProgress(progress: Float) {
        this.progress = progress
        // The spring may overshoot, which is only wanted for the scale.
        val fraction = progress.coerceIn(0f, 1f)
        val openCornerSize = fab.width / 2f
        val closedCornerSize = closedShapeAppearanceModel.topLeftCornerSize
            .getCornerSize(RectF(0f, 0f, fab.width.toFloat(), fab.height.toFloat()))
        fab.shapeAppearanceModel = closedShapeAppearanceModel.withCornerSize(
            closedCornerSize + (openCornerSize - closedCornerSize) * fraction
        )
        fab.backgroundTintList = ColorStateList.valueOf(
            argbEvaluator.evaluate(fraction, closedContainerColor, openContainerColor) as Int
        )
        fab.imageTintList = ColorStateList.valueOf(
            argbEvaluator.evaluate(fraction, closedIconColor, openIconColor) as Int
        )
        fab.drawable.level = (fraction * 10000).toInt()
        itemsLayout.apply {
            isInvisible = fraction == 0f
            alpha = fraction
            pivotX = if (layoutDirection == LAYOUT_DIRECTION_RTL) 0f else width.toFloat()
            pivotY = height.toFloat()
            val scale = 0.5f + 0.5f * progress
            scaleX = scale
            scaleY = scale
        }
    }

    override fun onSaveInstanceState(): Parcelable = State(super.onSaveInstanceState(), isOpen)

    override fun onRestoreInstanceState(state: Parcelable) {
        state as State
        super.onRestoreInstanceState(state.superState)
        isOpen = state.isOpen
    }

    @Parcelize
    private class State(val superState: Parcelable?, val isOpen: Boolean) : ParcelableState
}
