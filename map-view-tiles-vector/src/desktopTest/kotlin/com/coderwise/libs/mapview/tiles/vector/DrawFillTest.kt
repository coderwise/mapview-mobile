package com.coderwise.libs.mapview.tiles.vector

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.coderwise.libs.mapview.tiles.vector.mvt.GeometryType
import com.coderwise.libs.mapview.tiles.vector.mvt.MvtFeature
import com.coderwise.libs.mapview.tiles.vector.mvt.MvtLayer
import com.coderwise.libs.mapview.tiles.vector.mvt.TileGeometry
import kotlin.test.Test
import kotlin.test.assertEquals

/** An area is filled without antialiasing: its slanted edge has no blend of the two colours. */
class DrawFillTest {

    private val side = 128
    private val extent = 4096

    @Test
    fun `a slanted area edge has only the fill and the ground`() {
        // A triangle under the diagonal, so every row crosses its edge at a fraction of a pixel.
        val triangle = MvtFeature(
            type = GeometryType.POLYGON,
            geometry = TileGeometry(intArrayOf(0, 0, extent, extent, 0, extent), intArrayOf(0)),
            featureClass = "residential"
        )
        val fill = Color(0xFF336699)
        val style = VectorStyle(landuse = { LayerStyle(fill = fill) })
        val tile = buildRenderTile(listOf(MvtLayer("landuse", extent, listOf(triangle))), style)

        val bitmap = ImageBitmap(side, side)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(side.toFloat(), side.toFloat())) {
            drawRenderTile(tile, Color.White, zoom = 14, src = Rect(0f, 0f, 1f, 1f))
        }
        val pixels = bitmap.toPixelMap()

        val colours = (0 until side).flatMap { y -> (0 until side).map { x -> pixels[x, y].toArgb() } }.toSet()
        assertEquals(setOf(fill.toArgb(), Color.White.toArgb()), colours, "${colours.size} colours")
        assertEquals(fill.toArgb(), pixels[4, side - 4].toArgb())
        assertEquals(Color.White.toArgb(), pixels[side - 4, 4].toArgb())
    }
}
