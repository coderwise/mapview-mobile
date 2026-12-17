package com.coderwise.libs.mapview.tiles.vector

/**
 * Whether `VectorSlot` draws each tile into a bitmap off the UI thread unless told otherwise: the
 * default of its `rasterize`. True where there are threads to draw on (Android, iOS, macOS, desktop
 * JVM), where it takes a pan from replaying every tile's paths every frame to drawing images. False
 * on the web (JS and Wasm), where there is one thread: a bitmap would be drawn on the UI thread
 * anyway, once more on top of the frame, so the paths are drawn in place.
 */
expect val RasterizeByDefault: Boolean

/**
 * How many tiles are rasterised at once. Two on phones, where a fast pan brings a screenful of
 * tiles into view at once and every core more is one the UI thread may need; more on the desktop,
 * which has cores to spare and where two threads leave new ground flat for longer than it needs.
 */
internal expect val RasterParallelism: Int
