package com.coderwise.libs.mapview.tiles.vector

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.coderwise.libs.mapview.tiles.vector.mvt.GeometryType
import com.coderwise.libs.mapview.tiles.vector.mvt.MvtFeature
import com.coderwise.libs.mapview.tiles.vector.mvt.MvtLayer

/**
 * A tile's geometry pre-flattened into a few merged paths, ready to draw with a scale transform.
 *
 * Immutable once built, and says so: a slot holding one is then a composable that can be skipped,
 * so a recomposition that reaches it neither rebuilds its draw lambda nor invalidates its drawing.
 */
@Immutable
class RenderTile internal constructor(internal val ops: List<TileDrawOp>) {
    /**
     * Held while this tile's paths are being drawn off the UI thread (see `VectorSlot`'s
     * `rasterize`): a Compose `Path` builds its Skia path the first time it is drawn, and two threads
     * doing that to one path close it under each other. Per tile, so different tiles still rasterise
     * in parallel.
     */
    internal val rasterLock = kotlinx.coroutines.sync.Mutex()

    /**
     * The bitmaps this tile was rasterised into, most recent first, for `VectorSlot`'s `rasterize`:
     * one of the whole tile, and those of parts of it. They live with the tile rather than with a
     * slot because the grid moves tiles between slots as the window shifts: a tile that comes back
     * after a small move back and forth is drawn from here, at once, not rasterised again behind a
     * blank. Past a source's last level many cells draw parts of one tile, and each part is kept
     * until [RasterCache]'s budget for parts runs out. Only a cache, so it goes when the tile does.
     *
     * Read by the draw phase on any thread, and replaced whole, never changed in place.
     */
    @kotlin.concurrent.Volatile
    internal var rasters: List<TileRaster> = emptyList()

    /** The bitmap of exactly [src], if there is one. */
    internal fun rasterOf(src: Rect): TileRaster? = rasters.firstOrNull { it.src == src }

    /** The sharpest bitmap that holds all of [src]: of those that do, the one of the least tile. */
    internal fun rasterHolding(src: Rect): TileRaster? =
        rasters.filter { it.src.holds(src) }.minByOrNull { it.src.width * it.src.height }
}

/** The whole of a tile, as a `src`. */
internal val WholeTile = Rect(0f, 0f, 1f, 1f)

internal fun Rect.holds(other: Rect) =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

/**
 * Where a tile's bitmaps are kept. A tile keeps one of its whole self, as it always has, replaced
 * as it is drawn again. Bitmaps of parts of tiles share a budget across every tile, the oldest going
 * first: past a source's last level there is a part for every cell anyone has panned over, and
 * unbudgeted those would add up to a tile's worth of memory per cell.
 */
internal object RasterCache {
    private val lock = Mutex()
    private val parts = ArrayDeque<Pair<RenderTile, TileRaster>>()
    private var pixels = 0L

    suspend fun keep(tile: RenderTile, raster: TileRaster) = lock.withLock {
        tile.rasterOf(raster.src)?.let { old -> parts.removeAll { it.second === old }; pixels -= old.pixels }
        tile.rasters = listOf(raster) + tile.rasters.filter { it.src != raster.src }
        if (raster.src == WholeTile) return@withLock
        parts.addLast(tile to raster)
        pixels += raster.pixels
        while (pixels > PART_BUDGET_PIXELS && parts.size > 1) {
            val (owner, oldest) = parts.removeFirst()
            pixels -= oldest.pixels
            owner.rasters = owner.rasters.filter { it !== oldest }
        }
    }

    private val TileRaster.pixels get() = image.width.toLong() * image.height

    /**
     * 32 million pixels, 128 MB: over a hundred 512 px cells, a 2x screen's over-zoomed cells several
     * times over.
     */
    private const val PART_BUDGET_PIXELS = 32L * 1024 * 1024
}

/** A tile's bitmap and the part of the tile ([src]) it shows. */
internal class TileRaster(
    val src: androidx.compose.ui.geometry.Rect,
    val zoom: Int,
    val magnification: Float,
    val image: androidx.compose.ui.graphics.ImageBitmap
) {
    /** Whether it is still what drawing the tile at this size and zoom would give. */
    fun fits(src: androidx.compose.ui.geometry.Rect, zoom: Int, magnification: Float, width: Int, height: Int) =
        this.src == src && this.zoom == zoom && this.magnification == magnification &&
            image.width == width && image.height == height
}

sealed interface TileDrawOp
private class FillOp(val path: Path, val color: Color) : TileDrawOp {
    /**
     * Filled without antialiasing. Antialiasing is most of what a fill costs: on dense tiles it
     * took filling from about 2 ms to 6-11 ms of a 25-37 ms tile on desktop. Its edges are what
     * it buys, and an area's edge is either under a stroke (a building's outline, a road) or
     * between two pale colours, where the steps don't show at the size a tile is drawn. Strokes
     * keep theirs: a road's edge is the one the eye follows.
     *
     * One paint per op, kept from draw to draw. Two threads drawing the same tile only read it.
     */
    val paint: Paint = Paint().apply {
        color = this@FillOp.color
        isAntiAlias = false
    }
}
private class StrokeOp(
    val path: Path,
    val color: Color,
    val width: ZoomWidth,
    val cap: StrokeCap,
    val join: StrokeJoin,
    /** Zoom below which this stroke isn't drawn at all — see [LayerStyle.strokeMinZoom]. */
    val minZoom: Int,
    /** Alternating on and off lengths, or null for a solid line — see [LayerStyle.dash]. */
    val dash: List<Dp>?,
    /**
     * Zoom from which this stroke isn't drawn any more (exclusive). Only the coarse line a
     * casing-bearing paint draws at low zoom has one — it and the casing/stroke pair are the same
     * road painted two ways, and the band each owns is what keeps them from being drawn together.
     * See [LayerStyle.casingMinZoom].
     */
    val maxZoom: Int = Int.MAX_VALUE
) : TileDrawOp {
    // The dash as Skia wants it, kept from one draw to the next: it depends on the dash, the density
    // and the scale the path is drawn through, and none of those change from frame to frame of a
    // pan. One immutable holder swapped in whole, so a draw that races another at worst builds the
    // same effect twice.
    private var effect: DashEffect? = null

    /** The dash for a draw at [density] and [widthScale], or null for a solid line. */
    fun dashEffect(density: Float, widthScale: Float, toPx: (Dp) -> Float): PathEffect? {
        val dash = dash ?: return null
        effect?.takeIf { it.density == density && it.widthScale == widthScale }?.let { return it.effect }
        return DashEffect(
            density,
            widthScale,
            PathEffect.dashPathEffect(FloatArray(dash.size) { toPx(dash[it]) / widthScale })
        ).also { effect = it }.effect
    }
}

private class DashEffect(val density: Float, val widthScale: Float, val effect: PathEffect)

/**
 * Flattens decoded [MvtLayer]s into merged [Path]s in normalised 0..1 tile coordinates,
 * one fill and one stroke path per styled layer (far fewer `drawPath` calls than per-feature).
 * Done once when a tile is decoded; the per-frame [drawRenderTile] only re-scales these paths.
 */
fun buildRenderTile(layers: List<MvtLayer>, style: VectorStyle): RenderTile {
    // Group each styled layer's ops into a fixed paint-rank bucket as we go, then emit buckets in
    // order — i.e. a canonical paint order independent of the tile's own layer order, which varies by
    // source (OpenFreeMap emits layers alphabetically, so `water` sits after roads and `boundary`
    // under everything; Evolyn uses yet another order). Bucketing reorders without the per-layer
    // `Pair` + `sortedBy` allocation an explicit sort would add to every tile decode.
    val buckets = arrayOfNulls<ArrayList<TileDrawOp>>(PAINT_RANK_COUNT)
    layers.forEach { layer ->
        if (layer.extent <= 0 || layer.name in NAME_ONLY_LAYERS) return@forEach
        val inv = 1f / layer.extent

        // One merged path pair per distinct paint used in this layer. Usually that is exactly one —
        // but `transportation` carries ferries as well as roads, and they cannot share a path
        // because they are not drawn alike.
        val paints = LinkedHashMap<LayerStyle, LayerPaths>()

        layer.features.forEach { feature ->
            val ls = style.paint(
                layer.name, feature.featureClass,
                subclass = layer.detail(feature, "subclass"), brunnel = layer.detail(feature, "brunnel")
            )
                ?: when (feature.type) {
                    GeometryType.POLYGON -> style.polygonFallback
                    GeometryType.LINE -> style.lineFallback
                    else -> null
                }
                ?: return@forEach
            val paths = paints.getOrPut(ls) { LayerPaths() }
            when (feature.type) {
                // A polygon is an area, and is painted only by a paint that says what an area
                // looks like — a fill. Its stroke, if it has one, is then that area's outline,
                // built from this same path rather than a second copy of the same rings: another
                // copy would double the path memory of the densest layer on the map, which is the
                // one being outlined.
                //
                // A paint with a stroke and no fill is a line paint, and a polygon takes nothing
                // from it. OpenMapTiles files pedestrian plazas and station platforms among the
                // roads, and tracing their rings with a road's paint fenced each one off behind a
                // phantom street.
                GeometryType.POLYGON ->
                    if (ls.fill != null) feature.appendNormalized(paths.fill(), inv, close = true)

                GeometryType.LINE ->
                    if (ls.stroke != null) feature.appendNormalized(paths.stroke(), inv, close = false)

                else -> Unit
            }
        }
        if (paints.isEmpty()) return@forEach

        // Append into this layer's rank bucket (fill below stroke); buckets keep insertion order, so
        // layers sharing a rank fall back to tile order. Within one layer the lighter paint goes
        // down first, so a motorway draws over the side street it meets rather than under it, and a
        // road crosses over a ferry line rather than being cut by it. Ranked by the wide end of each
        // ramp, which is a property of the paint — the order must not change from zoom to zoom.
        val bucket = buckets[paintRank(layer.name)]
            ?: ArrayList<TileDrawOp>(2).also { buckets[paintRank(layer.name)] = it }
        val ordered = paints.entries
            .sortedBy { (paint, _) -> maxOf(paint.strokeWidth.widest, paint.casingWidth.widest).value }

        // Three passes over the layer's paints, not one pass per paint. The casing is the same
        // geometry drawn wider, underneath, so every casing in the layer has to be down before any
        // road is drawn over it: with one paint per road class, drawing each class's casing and
        // road together would let a motorway's dark edge cut straight across the residential
        // street it meets, instead of the street running under it.
        ordered.forEach { (paint, paths) ->
            paths.fillPath?.let { path -> paint.fill?.let { bucket.add(FillOp(path, it)) } }
        }
        ordered.forEach { (paint, paths) ->
            paths.strokePath?.let { path ->
                paint.casing?.let {
                    bucket.add(
                        StrokeOp(
                            path, it, paint.casingWidth, paint.cap, paint.join, paint.lineMinZoom(),
                            dash = null
                        )
                    )
                }
                // The same road, below the zoom where a casing is worth drawing: one line in the
                // casing's colour, standing in for both passes. Emitted here rather than with the
                // strokes so it sits where the casing it replaces would have — nothing else in the
                // layer draws in its band, so the position only has to be defensible, not load-bearing.
                paint.coarseLine()?.let { color ->
                    bucket.add(
                        StrokeOp(
                            path, color, paint.strokeWidth, paint.cap, paint.join,
                            minZoom = paint.strokeMinZoom, dash = paint.dash,
                            maxZoom = paint.casingMinZoom
                        )
                    )
                }
            }
        }
        ordered.forEach { (paint, paths) ->
            paint.stroke?.let { color ->
                fun stroke(path: Path) = bucket.add(
                    StrokeOp(
                        path, color, paint.strokeWidth, paint.cap, paint.join, paint.lineMinZoom(),
                        paint.dash
                    )
                )
                // The lines, and then the outline of anything filled — which shares the fill's path.
                paths.strokePath?.let(::stroke)
                paths.fillPath?.let(::stroke)
            }
        }
    }

    val ops = ArrayList<TileDrawOp>()
    for (bucket in buckets) bucket?.let { ops.addAll(it) }
    return RenderTile(ops)
}

/**
 * Layers that exist to carry names and are never drawn. `water_name` holds stream lines that
 * `waterway` already draws, and a layer with no paint of its own falls to the geometry fallbacks,
 * which would draw them a second time in grey.
 */
private val NAME_ONLY_LAYERS = setOf("poi", "water_name", "mountain_peak")

/**
 * Zoom from which this paint's casing-and-stroke pair draws — its own gate, or the zoom below which
 * the pair gives way to a single [LayerStyle.coarseLine], whichever is higher.
 */
private fun LayerStyle.lineMinZoom(): Int =
    if (casing != null) maxOf(strokeMinZoom, casingMinZoom) else strokeMinZoom

/**
 * The colour this paint draws as one line below [LayerStyle.casingMinZoom], or null if it has no
 * such band — a paint with no casing has nothing to collapse, and one that keeps its casing at
 * every zoom never leaves the band unclaimed.
 */
private fun LayerStyle.coarseLine(): Color? =
    if (casing == null || casingMinZoom <= strokeMinZoom) null else coarse ?: casing

/**
 * The merged geometry drawn with one paint: everything filled, and everything stroked as a line.
 * A filled polygon's outline is stroked from [fillPath] rather than copied into [strokePath].
 */
private class LayerPaths {
    var fillPath: Path? = null
        private set
    var strokePath: Path? = null
        private set

    fun fill(): Path = fillPath ?: Path().also { fillPath = it }
    fun stroke(): Path = strokePath ?: Path().also { strokePath = it }
}

/**
 * Canonical paint order (bottom to top) for the OMT layers this style paints, used instead of the
 * tile's own layer order (which varies by source). Unlisted layers (the geometry-type fallbacks) get
 * [DEFAULT_PAINT_RANK], just below water, so an unrecognised area fill can never hide it.
 */
private val PAINT_ORDER: Map<String, Int> = listOf(
    // Land use under land cover, not over it: a wood inside a residential area is still a wood,
    // and the built-up tint drawn on top of it would grey it out.
    "landuse", "landcover", "park", "aeroway",
    "water", "waterway",
    "building",
    "transportation_casing", "transportation",
    "boundary",
).withIndex().associate { (i, name) -> name to i }

private val DEFAULT_PAINT_RANK: Int = PAINT_ORDER.getValue("water") - 1
private val PAINT_RANK_COUNT: Int = PAINT_ORDER.size

private fun paintRank(name: String): Int = PAINT_ORDER[name] ?: DEFAULT_PAINT_RANK

/** Appends a feature's parts to [path] in normalised 0..1 coordinates (multiply tile coords by [inv]). */
private fun MvtFeature.appendNormalized(path: Path, inv: Float, close: Boolean) {
    val coords = geometry.coords
    for (k in 0 until geometry.partCount) {
        val start = geometry.partStarts[k]
        val end = geometry.partEnd(k)
        for (v in start until end) {
            val x = coords[2 * v] * inv
            val y = coords[2 * v + 1] * inv
            if (v == start) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (close) path.close()
    }
}

/**
 * Draws the [src] fraction of a pre-flattened [RenderTile] into this slot.
 *
 * Normalised paths are scaled to the slot's pixel box, expanded by [TILE_BLEED] on every side so
 * fills fully cover the boundary column — otherwise antialiased edges leave a hairline seam at
 * every tile border. The canvas clips the overflow.
 *
 * Stroke widths are resolved against [zoom] and the display, then divided back out of the scale, so
 * a road is the same thickness to the eye on any screen and a motorway is a hairline at z8 and a
 * ribbon at z17 ([ZoomWidth]). [zoom] is the zoom of the cell being drawn, not of the geometry, so
 * an over-zoomed ancestor's roads are drawn at the width the view is asking for.
 *
 * [src] is a fraction of the tile in `0..1`: the whole of it for a tile at its own zoom, and a
 * smaller square of an ancestor's when the view has zoomed past what the source carries.
 *
 * [magnification] is how much bigger than it was measured the slot is shown, when whatever lays it
 * out scales it up — `LocalTileMagnification` in `:map-view`. A road is drawn at the width the style
 * asks for in the slot's own pixels, so it is divided by this to stay that wide on screen.
 */
fun DrawScope.drawRenderTile(
    renderTile: RenderTile,
    background: Color,
    zoom: Int,
    src: Rect,
    magnification: Float = 1f,
) {
    clipRect {
        drawRect(color = background)
        if (renderTile.ops.isEmpty() || src.width <= 0f || src.height <= 0f) return@clipRect

        val scaleX = size.width + TILE_BLEED * 2
        val scaleY = size.height + TILE_BLEED * 2
        val widthScale = strokeWidthScale(scaleX, scaleY, src, magnification)
        val matrix = srcMatrix(scaleX, scaleY, src)
        withTransform({ transform(matrix) }) {
            renderTile.ops.forEach { op ->
                when (op) {
                    is FillOp -> drawIntoCanvas { it.drawPath(op.path, op.paint) }
                    // A gated stroke is skipped outright, not drawn thin: the point is not to pay
                    // for tracing the geometry at all (see [LayerStyle.strokeMinZoom]).
                    is StrokeOp -> if (zoom >= op.minZoom && zoom < op.maxZoom) {
                        val width = op.width.at(zoom)
                        drawPath(
                        op.path,
                        color = op.color,
                        // The stroke is drawn inside a transform scaled by widthScale, so divide
                        // it back out: op.width.at(zoom).toPx() is what lands on the screen — in
                        // the pixels this was measured in, which is why [magnification] is part
                        // of it: whatever scales the whole slot up scales the road with it.
                        style = Stroke(
                            width = width.toPx() / widthScale,
                            cap = capFor(op.cap, width, dashed = op.dash != null),
                            join = joinFor(op.join, width),
                            miter = THIN_STROKE_MITER,
                            // Divided by the same scale, for the same reason: a dash is a length
                            // on screen, not in the normalised tile it is drawn inside.
                            pathEffect = op.dashEffect(density, widthScale) { it.toPx() }
                        )
                    )
                    }
                }
            }
        }
    }
}

/**
 * The transform that puts the [src] fraction of a tile's normalised paths where the slot wants them.
 *
 * Applied to a point, the calls compose back to front: blow the tile's `[0,1]` coordinates up so
 * that [src] is a unit square, slide [src]'s corner down to the origin, scale to the bled slot box,
 * and shift by the bleed. So [src] — and only it — covers the box, and the rest of the tile lands
 * outside it for [clipRect] to drop. A full-tile [src] is the identity on the first two steps,
 * which is what a tile at its own zoom draws through.
 *
 * Extracted from [drawRenderTile] so it can be checked without a canvas, the same way
 * [strokeWidthScale] is: an over-zoomed cell that lands off its own box draws nothing at all, and
 * on screen that is indistinguishable from a tile that never arrived.
 */
internal fun srcMatrix(scaleX: Float, scaleY: Float, src: Rect): Matrix = Matrix().apply {
    translate(-TILE_BLEED, -TILE_BLEED)
    scale(scaleX, scaleY)
    translate(-src.left / src.width, -src.top / src.height)
    scale(1f / src.width, 1f / src.height)
}

/**
 * The total scale a stroke width is divided by before being handed to [Stroke], so that what lands
 * on screen is the width the style asked for.
 *
 * Both scales in the draw transform count: the slot box ([scaleX]/[scaleY]), and the magnification
 * an over-zoomed ancestor's normalised paths are blown up by, which is `1/src.width`. Only the box
 * scale used to be divided out, so an over-zoomed road came out that many times too thick — four
 * times at z16 and eight at z17 off a z14 source, which is every vector source shipped.
 *
 * And the third: a slot measured smaller than it is shown, because it would not fit [MapView]'s
 * limit on a tile's size, is scaled up by the layer it is placed in, outside anything drawn here.
 * That is [magnification], and it is the same thing again from the other side: a road drawn at
 * 3 dp in a slot shown at four times its size is 12.
 */
internal fun strokeWidthScale(scaleX: Float, scaleY: Float, src: Rect, magnification: Float = 1f): Float =
    (scaleX + scaleY) / 2f * (2f / (src.width + src.height)) * magnification

/**
 * The ends a stroke [width] wide is drawn with: flat instead of round on a thin line. The thin lines
 * are the dense ones — footpaths, side streets, service roads, rail — and they come in short pieces,
 * each with a round end traced at both ends. Flat ends with [joinFor]'s square corners made them
 * 25-35% cheaper to draw on desktop, and on real tiles drawn at phone size the two looked the same
 * even enlarged: 1-3% of a tile's pixels change, at the dead ends of footpaths and side streets.
 *
 * A dashed line keeps its ends: each dash is a piece with two ends, and flat ones would shorten every
 * dash by the line's width. Wider roads keep round ends, so a dead end stays rounded.
 */
internal fun capFor(cap: StrokeCap, width: Dp, dashed: Boolean): StrokeCap =
    if (cap == StrokeCap.Round && width <= THIN_STROKE && !dashed) StrokeCap.Butt else cap

/**
 * The join a stroke [width] wide is drawn with: square instead of round on a thin line. A round join
 * is a small arc traced at every vertex; on a line this thin, a few pixels across, round and square
 * corners look the same. Wider roads keep round joins, so their bends stay smooth.
 */
internal fun joinFor(join: StrokeJoin, width: Dp): StrokeJoin =
    if (join == StrokeJoin.Round && width <= THIN_STROKE) StrokeJoin.Miter else join

/** The widest a stroke is to count as thin for [capFor] and [joinFor]. */
internal val THIN_STROKE: Dp = 2.5.dp

/**
 * How far a square join may stick out, in widths of the line, before it is cut off. Skia's default,
 * 4, lets a hairpin on a footpath grow a spike twice as long as the line is wide; at 2 a corner
 * sharper than 60 degrees is cut flat instead.
 */
private const val THIN_STROKE_MITER = 2f

/** Sub-pixel overdraw on each slot edge to hide antialiased seams between adjacent tiles. */
internal const val TILE_BLEED = 0.5f
