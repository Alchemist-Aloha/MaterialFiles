/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback

class ListDiffer<T>(
    private val updateCallback: ListUpdateCallback,
    private val diffCallback: DiffUtil.ItemCallback<T>,
    /** A key that is equal exactly when [diffCallback] considers two items the same. */
    private val getKey: ((T) -> Any)? = null
) {
    private var _list: List<T> = emptyList()
    var list: List<T>
        get() = _list
        set(newList) {
            if (newList === _list || newList.isEmpty() && _list.isEmpty()) {
                return
            }
            if (newList.isEmpty()) {
                val oldListSize = _list.size
                _list = emptyList()
                updateCallback.onRemoved(0, oldListSize)
                return
            }
            if (_list.isEmpty()) {
                _list = newList
                updateCallback.onInserted(0, newList.size)
                return
            }
            val oldList = _list
            if (getKey != null && updateInOrder(oldList, newList, getKey)) {
                return
            }
            val result = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int {
                    return oldList.size
                }

                override fun getNewListSize(): Int {
                    return newList.size
                }

                override fun areItemsTheSame(
                    oldItemPosition: Int,
                    newItemPosition: Int
                ): Boolean {
                    val oldItem: T? = oldList[oldItemPosition]
                    val newItem: T? = newList[newItemPosition]
                    return if (oldItem != null && newItem != null) {
                        diffCallback.areItemsTheSame(oldItem, newItem)
                    } else {
                        oldItem == null && newItem == null
                    }
                }

                override fun areContentsTheSame(
                    oldItemPosition: Int,
                    newItemPosition: Int
                ): Boolean {
                    val oldItem: T? = oldList[oldItemPosition]
                    val newItem: T? = newList[newItemPosition]
                    return if (oldItem != null && newItem != null) {
                        diffCallback.areContentsTheSame(oldItem, newItem)
                    } else if (oldItem == null && newItem == null) {
                        true
                    } else {
                        throw AssertionError()
                    }
                }

                override fun getChangePayload(
                    oldItemPosition: Int,
                    newItemPosition: Int
                ): Any? {
                    val oldItem: T? = oldList[oldItemPosition]
                    val newItem: T? = newList[newItemPosition]
                    return if (oldItem != null && newItem != null) {
                        diffCallback.getChangePayload(oldItem, newItem)
                    } else {
                        throw AssertionError()
                    }
                }
            })
            _list = newList
            result.dispatchUpdatesTo(updateCallback)
        }

    /**
     * Updates the list in linear time if no item was moved, because [DiffUtil] takes quadratic time
     * in the number of changes, which is too slow for a large list that is loaded progressively.
     */
    private fun updateInOrder(oldList: List<T>, newList: List<T>, getKey: (T) -> Any): Boolean {
        val oldPositions = HashMap<Any, Int>(oldList.size * 2)
        oldList.forEachIndexed { index, item -> oldPositions[getKey(item)] = index }
        val newToOldPositions = IntArray(newList.size) { oldPositions[getKey(newList[it])] ?: -1 }
        var lastOldPosition = -1
        for (oldPosition in newToOldPositions) {
            if (oldPosition != -1) {
                if (oldPosition <= lastOldPosition) {
                    return false
                }
                lastOldPosition = oldPosition
            }
        }
        _list = newList
        // Go backwards so that the positions of the items yet to be handled remain valid.
        var oldEnd = oldList.size
        var newEnd = newList.size
        for (newPosition in newList.lastIndex downTo -1) {
            val oldPosition = if (newPosition != -1) newToOldPositions[newPosition] else -1
            if (newPosition != -1 && oldPosition == -1) {
                continue
            }
            val oldStart = oldPosition + 1
            if (oldEnd > oldStart) {
                updateCallback.onRemoved(oldStart, oldEnd - oldStart)
            }
            val newStart = newPosition + 1
            if (newEnd > newStart) {
                updateCallback.onInserted(oldStart, newEnd - newStart)
            }
            if (newPosition != -1) {
                val oldItem = oldList[oldPosition]
                val newItem = newList[newPosition]
                if (!diffCallback.areContentsTheSame(oldItem!!, newItem!!)) {
                    updateCallback.onChanged(
                        oldPosition, 1, diffCallback.getChangePayload(oldItem, newItem)
                    )
                }
            }
            oldEnd = oldPosition
            newEnd = newPosition
        }
        return true
    }
}
