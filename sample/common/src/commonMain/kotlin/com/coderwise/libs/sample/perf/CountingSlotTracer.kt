package com.coderwise.libs.sample.perf

import androidx.compose.ui.geometry.Rect
import com.coderwise.libs.mapview.tiles.vector.VectorSlotTracer

/**
 * Counts how the rasterised vector slots drew and prints a line every [every] draws: how many drew
 * their own bitmap, a crop of one, the one they held, or the flat colour, and how many bitmaps were
 * not the slot's size (a bitmap drawn unscaled at its own size is a tile too small for its slot).
 *
 * Slots draw on the render thread, so this keeps to counting; it is not safe to read from another.
 */
class CountingSlotTracer(private val every: Int = 60) : VectorSlotTracer {
    private val counts = HashMap<String, Int>()
    private var mismatched = 0
    private var total = 0
    private var example = ""

    override fun onDraw(
        branch: String,
        slotWidth: Int,
        slotHeight: Int,
        imageWidth: Int,
        imageHeight: Int,
        zoom: Int,
        src: Rect
    ) {
        counts[branch] = (counts[branch] ?: 0) + 1
        if (imageWidth != 0 && (imageWidth != slotWidth || imageHeight != slotHeight)) {
            mismatched++
            if (example.isEmpty()) {
                example = "$branch slot=${slotWidth}x$slotHeight image=${imageWidth}x$imageHeight z=$zoom src=$src"
            }
        }
        if (++total % every == 0) {
            println("[slot-trace] draws=$total $counts sizeMismatch=$mismatched${if (example.isEmpty()) "" else " e.g. $example"}")
            counts.clear()
            mismatched = 0
            example = ""
        }
    }
}
