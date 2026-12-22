/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R

/** An adapter whose items can be reordered by dragging their handles. */
abstract class ReorderableAdapter<T, VH : RecyclerView.ViewHolder> : SimpleAdapter<T, VH>() {
    private val itemTouchHelper = ItemTouchHelper(Callback())

    /** Called once after an item is dropped at a new position. */
    protected abstract fun onItemMoved(fromPosition: Int, toPosition: Int)

    @SuppressLint("ClickableViewAccessibility")
    protected fun setDragHandle(holder: VH, handleView: View) {
        handleView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                itemTouchHelper.startDrag(holder)
            }
            // Always consume the event so that the item itself is neither pressed nor clicked.
            true
        }
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)

        itemTouchHelper.attachToRecyclerView(recyclerView)
    }

    private inner class Callback : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
    ) {
        private var dragStartPosition = RecyclerView.NO_POSITION

        override fun isLongPressDragEnabled(): Boolean = false

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)

            if (viewHolder != null && actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                dragStartPosition = viewHolder.bindingAdapterPosition
                viewHolder.itemView.translationZ =
                    viewHolder.itemView.resources.getDimension(R.dimen.dragged_item_elevation)
            }
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)

            viewHolder.itemView.translationZ = 0f
            val fromPosition = dragStartPosition
            dragStartPosition = RecyclerView.NO_POSITION
            val toPosition = viewHolder.bindingAdapterPosition
            if (fromPosition != RecyclerView.NO_POSITION && toPosition != RecyclerView.NO_POSITION
                && fromPosition != toPosition) {
                // This might be called during layout, when the list cannot be updated.
                recyclerView.post { onItemMoved(fromPosition, toPosition) }
            }
        }
    }
}
