/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ListDifferTest {
    private data class Item(val id: Int, val content: Int)

    private class Callback : DiffUtil.ItemCallback<Item>() {
        var itemComparisonCount = 0

        override fun areItemsTheSame(oldItem: Item, newItem: Item): Boolean {
            ++itemComparisonCount
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: Item, newItem: Item): Boolean = oldItem == newItem
    }

    /** Applies updates like RecyclerView does, with `null` for items that need to be bound. */
    private class Mirror : ListUpdateCallback {
        val items = mutableListOf<Item?>()

        override fun onInserted(position: Int, count: Int) {
            items.addAll(position, List(count) { null })
        }

        override fun onRemoved(position: Int, count: Int) {
            items.subList(position, position + count).clear()
        }

        override fun onMoved(fromPosition: Int, toPosition: Int) {
            items.add(toPosition, items.removeAt(fromPosition))
        }

        override fun onChanged(position: Int, count: Int, payload: Any?) {
            for (index in position..<position + count) {
                items[index] = null
            }
        }
    }

    private fun assertUpdates(from: List<Item>, to: List<Item>, callback: Callback = Callback()) {
        val mirror = Mirror()
        val differ = ListDiffer(mirror, callback, Item::id)
        differ.list = from
        mirror.items.indices.forEach { mirror.items[it] = from[it] }
        differ.list = to
        assertEquals(to, differ.list)
        assertEquals(to.size, mirror.items.size)
        mirror.items.forEachIndexed { index, item ->
            assertTrue("Stale item at $index: $item", item == null || item == to[index])
        }
    }

    @Test
    fun updatesMatchNewListWithAndWithoutMoves() {
        val random = Random(1)
        repeat(2000) {
            fun randomList() = (0..<12).filter { random.nextBoolean() }
                .map { Item(it, random.nextInt(2)) }
            val from = randomList()
            val to = randomList()
            assertUpdates(from, to)
            assertUpdates(from, to.shuffled(random))
        }
    }

    @Test
    fun interleavedInsertionsIntoLargeListDoNotNeedDiffUtil() {
        val callback = Callback()
        val all = List(20_000) { Item(it, 0) }
        assertUpdates(all.filter { it.id % 2 == 0 }, all, callback)
        assertEquals(0, callback.itemComparisonCount)
    }
}
