package com.coderwise.libs.mapview.tiles.vector

/**
 * How many tiles are rasterised at once. Two on phones, where a fast pan brings a screenful of
 * tiles into view at once and every core more is one the UI thread may need; more on the desktop,
 * which has cores to spare. One on the web, where there is only the UI thread.
 */
internal expect val RasterParallelism: Int
