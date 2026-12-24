package com.coderwise.libs.mapview.tiles.vector

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** [VectorSlot] drawn for real, with its tile's bitmap arriving the way it does on a map. */
@OptIn(ExperimentalTestApi::class)
class VectorSlotTest {

    private val side = 64

    private fun filled(color: Color): ImageBitmap = ImageBitmap(side, side).also {
        Canvas(it).drawRect(0f, 0f, side.toFloat(), side.toFloat(), Paint().apply { this.color = color })
    }

    /**
     * A slot made while another slot of the same tile is still drawing its bitmap — a cell rebuilt
     * mid-render, as the window moves or the zoom changes. That draw can't be stopped, and it hands
     * the bitmap to the tile when it finishes. The new slot finds it there and must show it: it had
     * already drawn the land colour, and nothing else redraws it until the map moves.
     */
    @Test
    fun `a bitmap another slot drew while this one waited shows without the map moving`() {
        val render = RenderTile(emptyList())
        runBlocking { render.rasterLock.lock() }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    VectorSlot(render, Color.White, WholeTile, zoom = 5, modifier = Modifier.size(side.dp))
                }
            }
            waitForIdle()
            assertEquals(Color.White.toArgb(), onRoot().captureToImage().toPixelMap()[side / 2, side / 2].toArgb())

            // The other slot's draw finishes: its bitmap goes to the tile, and the lock is let go.
            runBlocking { RasterCache.keep(render, TileRaster(WholeTile, 5, 1f, filled(Color.Red))) }
            render.rasterLock.unlock()
            waitForIdle()

            assertEquals(Color.Red.toArgb(), onRoot().captureToImage().toPixelMap()[side / 2, side / 2].toArgb())
        }
    }

    /**
     * A cell zoomed out onto: its tile is here but not drawn, and neither is the ancestor standing in.
     * The ancestor is drawn first, so the cell shows that while its own bitmap is still to come.
     */
    @Test
    fun `a stand-in nobody has drawn yet is drawn before the tile it stands in for`() {
        val tile = RenderTile(emptyList())
        val ancestor = RenderTile(emptyList())
        // Holds the tile's own drawing back, so what shows is the stand-in or nothing.
        runBlocking { tile.rasterLock.lock() }
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    VectorSlot(
                        tile, Color.White, WholeTile, zoom = 5, modifier = Modifier.size(side.dp),
                        standIn = ancestor, standInSrc = Rect(0f, 0f, 0.5f, 0.5f)
                    )
                }
            }
            waitUntil(timeoutMillis = 5_000) { ancestor.rasterHolding(WholeTile) != null }
            assertEquals(null, tile.rasterHolding(WholeTile))
            // Half the ancestor's width is one level up, and it is styled as that level.
            assertEquals(4, ancestor.rasterOf(WholeTile)?.zoom)
            tile.rasterLock.unlock()
            waitUntil(timeoutMillis = 5_000) { tile.rasterHolding(WholeTile) != null }
        }
    }
}
