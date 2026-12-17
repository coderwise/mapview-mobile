package com.coderwise.libs.mapview.tiles.vector

actual val RasterizeByDefault: Boolean = true

// iOS and macOS alike: not yet measured past two.
internal actual val RasterParallelism: Int = 2
