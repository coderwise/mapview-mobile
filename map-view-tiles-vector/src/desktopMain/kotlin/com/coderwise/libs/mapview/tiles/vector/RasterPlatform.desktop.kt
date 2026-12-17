package com.coderwise.libs.mapview.tiles.vector

actual val RasterizeByDefault: Boolean = true

// Half the cores, between two and six: the other half is left to the UI thread, Skia's own
// threads and tile decoding.
internal actual val RasterParallelism: Int =
    (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)
