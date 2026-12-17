package com.coderwise.libs.mapview.tiles.vector

// One thread: `Dispatchers.Default` is the UI thread here.
actual val RasterizeByDefault: Boolean = false

internal actual val RasterParallelism: Int = 1
