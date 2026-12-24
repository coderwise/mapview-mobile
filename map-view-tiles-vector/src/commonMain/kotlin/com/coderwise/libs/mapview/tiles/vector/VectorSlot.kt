package com.coderwise.libs.mapview.tiles.vector

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.coderwise.libs.mapview.tiles.vector.mvt.GeometryType
import com.coderwise.libs.mapview.tiles.vector.mvt.MvtFeature
import com.coderwise.libs.mapview.tiles.vector.mvt.MvtLayer
import com.coderwise.libs.mapview.tiles.vector.mvt.decodeMvt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds

/**
 * Decodes a vector tile into the paths that draw it, in the colours [style] asks for.
 *
 * Costs tens of milliseconds, so it takes itself off the main thread rather than asking the caller
 * to remember: a tile decoded where a composable started it is a tile decoded on the UI thread, and
 * tens of milliseconds there is a frame and a half. Still better decoded upstream of the view
 * entirely, so that a tile is decoded once when it arrives rather than whenever a slot wants it.
 *
 * Widths are not baked in: they are [ZoomWidth]s resolved against the zoom the slot is drawing at,
 * so one decoded tile serves every zoom it is stretched over. [zoom] is the level the tile was cut
 * at, which is what the labels gate on.
 */
suspend fun decodeVectorTile(
    zoom: Int,
    bytes: ByteArray,
    style: VectorStyle = VectorStyle()
): VectorTile? = withContext(Dispatchers.Default) {
    runCatching {
        val layers = decodeMvt(
            bytes,
            keep = style.decodedLayers(),
            classLayers = CLASS_LAYERS,
            nameLayers = LABELLED_LAYERS,
            // Only a style that reads them pays for the extra tags.
            detailLayers = style.detailLayers()
        )
        VectorTile(
            render = buildRenderTile(layers, style),
            labels = labelsOf(layers, style),
            background = style.background,
            ink = style.ink,
            halo = style.halo,
            waterInk = style.waterInk,
            water = waterPath(layers),
            zoom = zoom
        )
    }.getOrNull()
}

/**
 * One slot's worth of vector tile: draws the [src] fraction of an already-decoded [tile].
 *
 * Paths outlive recomposition, so panning and zooming is a transform and a handful of `drawPath`
 * calls however far the tile is magnified. Line widths are applied at draw time, so a road stays
 * the same width on screen instead of fattening with the magnification.
 *
 * [zoom] is **the zoom the camera is at**, floored — not the level the tile was cut at, and not the
 * level of the cell drawing it. It is what the widths and the zoom gates are resolved against, so
 * a magnified tile's roads come out at the width the view is asking for rather than the width its
 * own level wanted, and a gate above the deepest level a source ships still opens.
 *
 * Handing it the tile's own level instead is the mistake to avoid, and `shown.key.z` and the
 * cell's `key.z` are both that: a source that stops at z14 has a grid that stops at z14, so a gate
 * set at z15 never opens and a road never grows past the width z14 asked for however far you zoom
 * in. Derive it from the camera — `derivedStateOf { floor(camera.zoom).toInt() }`, so the slots
 * hear about it when the level changes and not on every frame of a pinch.
 */
@Composable
fun VectorSlot(
    tile: VectorTile,
    src: Rect,
    zoom: Int = tile.zoom,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
    cache: () -> Boolean = Cached,
    magnification: () -> Float = Unmagnified,
    rasterize: Boolean = true,
    ground: Any? = null,
    standIn: VectorTile? = null,
    standInSrc: Rect = Rect(0f, 0f, 1f, 1f)
) = VectorSlot(
    tile.render, tile.background, src, zoom, modifier, alpha, cache, magnification, rasterize, ground,
    standIn?.render, standInSrc
)

/**
 * The same, for a caller holding its own decoded tile: everything here needs is the paths and the
 * colour behind them.
 *
 * Each tile draws into a graphics layer of its own, and that is what makes a pan cheap: the draw
 * list is captured once, so moving the grid moves a layer instead of re-tracing every stroke of
 * every tile on every frame.
 *
 * [cache] asks for a *compositing* layer on top of that — the geometry is rasterised into a
 * texture once and the texture reused until the drawing changes, so a pan blends textures rather
 * than rasterising every path again. It is **on by default**, because on a real device it is the
 * difference between a map that follows your finger and one that does not, and on a dense tile it
 * is not close. Panning central London at z14 on a Pixel 7:
 *
 * | pan | without | with |
 * |---|---|---|
 * | drag | 100% of frames janky, 200 ms median | 10% janky, 11 ms |
 * | fling | 58% janky, 61 ms median | 18-21% janky, 22-24 ms |
 *
 * Without it the bottleneck is not Compose at all — the UI thread sits in `postAndWait` while the
 * render thread spends over a hundred milliseconds a frame in Skia, re-rasterising the same few
 * thousand paths into the same masks because the map moved. A texture is drawn once.
 *
 * It costs a texture per visible tile in graphics memory and it is still cheaper than not having
 * it: the same pan measured 210 MB of graphics memory with it against 263 MB without, because the
 * path-mask atlas Skia churns when every path moves every frame is bigger than the tiles are.
 *
 * A lambda rather than a flag because it is read in the draw phase, so a caller that does want to
 * turn it off — a map that never moves, a device short of graphics memory — can answer it per
 * frame from what the gesture is doing, and change its mind without recomposing the grid.
 *
 * An earlier measurement on an emulator said the opposite, that caching made a fling far worse.
 * That was the emulator: it rasterises in software, where a texture is expensive and a path is not.
 * Do not tune this on one.
 *
 * [alpha] is applied as a layer property, not per draw op, so fading a tile in does not invalidate
 * its drawing. Without [cache] the alpha is what the layer is for, and it modulates instead.
 *
 * [magnification] is how much the layer this is placed in scales it up — `LocalTileMagnification`
 * from `:map-view`, which is what a source that stops at z14 reaches by z17 on a dense screen. Road
 * widths are in the slot's own pixels, so without it they come out that many times too thick. Like
 * [cache] it is read in the draw phase, so a change redraws the tile and recomposes nothing.
 */
@Composable
fun VectorSlot(
    render: RenderTile,
    background: Color,
    src: Rect,
    zoom: Int,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
    cache: () -> Boolean = Cached,
    magnification: () -> Float = Unmagnified,
    rasterize: Boolean = true,
    ground: Any? = null,
    standIn: RenderTile? = null,
    standInSrc: Rect = Rect(0f, 0f, 1f, 1f)
) {
    val tracer = LocalVectorSlotTracer.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Counts the times the stand-in was drawn for this slot. What a tile holds is not state, so this is
    // what redraws the slot when its stand-in has something to show.
    var backed by remember { mutableIntStateOf(0) }
    val back = standIn?.let { StandInCrop(it, standInSrc) }
    val bitmap = if (rasterize) {
        rememberTileBitmap(render, background, zoom, src, size, ground ?: render, magnification, back) { backed++ }
    } else {
        NoBitmap
    }
    Spacer(
        modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .graphicsLayer {
                this.alpha = alpha
                // Read here rather than in composition: this block runs in the draw phase, so a
                // caller that turns the cache off mid-gesture updates a layer property instead of
                // recomposing every tile on screen.
                compositingStrategy =
                    if (cache()) CompositingStrategy.Offscreen else CompositingStrategy.ModulateAlpha
            }
            .then(
                if (rasterize) {
                    // What to show until this slot's own bitmap lands, best first: the tile's bitmap
                    // for this very crop; what this slot last showed for the same ground; the part of
                    // a bigger bitmap of the tile that the crop is (an ancestor standing in for a tile
                    // still to come is a crop of its own, and so is a cell past the source's last
                    // level, blurred but not a flat square); and the land colour, which reads as a
                    // map still loading.
                    Modifier.drawBehind {
                        backed
                        val own = render.rasterOf(src)
                        val held = bitmap.value
                        val slotW = this.size.width.roundToInt()
                        val slotH = this.size.height.roundToInt()
                        val bigger = if (own == null && held == null) render.rasterHolding(src) else null
                        when {
                            own != null -> {
                                tracer?.onDraw("own", slotW, slotH, own.image.width, own.image.height, zoom, src)
                                drawImage(own.image, dstSize = IntSize(slotW, slotH))
                            }
                            held != null -> {
                                tracer?.onDraw("held", slotW, slotH, held.width, held.height, zoom, src)
                                drawImage(held, dstSize = IntSize(slotW, slotH))
                            }
                            bigger != null -> {
                                tracer?.onDraw("crop", slotW, slotH, bigger.image.width, bigger.image.height, zoom, src)
                                drawCrop(bigger, src, slotW, slotH)
                            }
                            // Nothing for this tile yet, but its ancestor was drawn: that, magnified, is a
                            // blurry map instead of a hole, until this tile's bitmap lands.
                            standIn?.rasterHolding(standInSrc) != null -> {
                                val back = standIn.rasterHolding(standInSrc)!!
                                tracer?.onDraw("standin", slotW, slotH, back.image.width, back.image.height, zoom, src)
                                drawCrop(back, standInSrc, slotW, slotH)
                            }
                            // Nothing rasterised yet for this ground: the land colour, which is cheap. Drawing
                            // the paths here instead is what rasterize exists to avoid — every tile a fast
                            // pan brings into view would be traced on the render thread on its first frame,
                            // which is the jank — and the bitmap is a few frames behind at most.
                            else -> {
                                tracer?.onDraw("flat", slotW, slotH, 0, 0, zoom, src)
                                drawRect(background)
                            }
                        }
                    }
                } else {
                    Modifier.drawBehind { drawRenderTile(render, background, zoom, src, magnification()) }
                }
            )
    )
}

/**
 * Told how each rasterised slot drew, for finding out why a map looks wrong while it moves: [branch]
 * says which bitmap was drawn — `own` (the tile's), `crop` (part of one, an ancestor standing in),
 * `held` (what the slot showed last for the same ground) or `flat` (nothing yet, the land colour) —
 * with the slot's size and the bitmap's in pixels, `0` when there was no bitmap.
 *
 * Called from the draw phase of every slot, on whatever thread draws, so an implementation keeps
 * to counting. Provide one with [LocalVectorSlotTracer] around the map; nothing is traced, and
 * nothing is paid, where there is none.
 */
fun interface VectorSlotTracer {
    fun onDraw(
        branch: String,
        slotWidth: Int,
        slotHeight: Int,
        imageWidth: Int,
        imageHeight: Int,
        zoom: Int,
        src: Rect
    )
}

/** The [VectorSlotTracer] the slots under it report to, or `null` for none, which is the default. */
val LocalVectorSlotTracer = staticCompositionLocalOf<VectorSlotTracer?> { null }

/** The part [src] of the tile that [raster] holds, scaled to a slot of [slotW] by [slotH]. */
private fun DrawScope.drawCrop(raster: TileRaster, src: Rect, slotW: Int, slotH: Int) {
    val w = raster.image.width
    val h = raster.image.height
    val left = ((src.left - raster.src.left) / raster.src.width * w).roundToInt()
    val top = ((src.top - raster.src.top) / raster.src.height * h).roundToInt()
    drawImage(
        raster.image,
        srcOffset = IntOffset(left, top),
        srcSize = IntSize(
            (src.width / raster.src.width * w).roundToInt().coerceAtLeast(1),
            (src.height / raster.src.height * h).roundToInt().coerceAtLeast(1)
        ),
        dstSize = IntSize(slotW, slotH)
    )
}

private const val RESIZE_SETTLE_MS = 120L

/** The longest side a tile's bitmap is rasterised at; a bigger slot has it drawn scaled up. */
private const val MAX_RASTER_PX = 1024f

/**
 * Where the slots under it rasterise their tiles, for `rasterize`. The default runs two tiles at a
 * time on [Dispatchers.Default]: a fast pan brings a screenful of tiles into view at once, and
 * unbounded that is every core the device has, the one the UI thread needs included. A tile whose
 * slot has left the screen by the time its turn comes is cancelled before it draws.
 *
 * Provide another around the map to change how many tiles are drawn at once, for example more on a
 * desktop with cores to spare: `Dispatchers.Default.limitedParallelism(4)`. No more than
 * two tiles start in one frame whatever this is, which on the web, where every dispatcher is the UI
 * thread, is what keeps the map moving while they are drawn.
 */
val LocalVectorRasterDispatcher = staticCompositionLocalOf<CoroutineDispatcher> { DefaultRasterDispatcher }

private val DefaultRasterDispatcher = Dispatchers.Default.limitedParallelism(2)

private val NoBitmap: State<ImageBitmap?> = mutableStateOf(null)

/**
 * The tile rasterised into a bitmap off the UI thread, for `rasterize`. Until the first one lands
 * the slot draws nothing, so whatever is stood in for the tile shows through; when the inputs
 * change (a new zoom level, a different magnification) the old bitmap stays on screen until the
 * new one is ready, so a tile never blinks out. The bitmap is the slot's size in pixels.
 */
@Composable
private fun rememberTileBitmap(
    render: RenderTile,
    background: Color,
    zoom: Int,
    src: Rect,
    size: IntSize,
    ground: Any,
    magnification: () -> Float,
    standIn: StandInCrop?,
    onStandIn: () -> Unit
): State<ImageBitmap?> {
    val density = LocalDensity.current
    val dispatcher = LocalVectorRasterDispatcher.current
    val direction = LocalLayoutDirection.current
    // Keyed on [ground], the place on the map this slot is showing. The grid hands a slot a different
    // tile as the window moves, and the last bitmap is that of the tile it had; but a slot is also
    // handed an ancestor standing in, then the tile itself, which is the same ground, and a bitmap
    // kept across that never blanks the arrival. A caller that does not say what the ground is gets
    // the careful answer, that a different tile is a different ground.
    val bitmap = remember(ground) { mutableStateOf<ImageBitmap?>(null) }
    // Not keys: a nearer stand-in arriving is no reason to start this tile's own bitmap again.
    val back by rememberUpdatedState(standIn)
    val backDrawn by rememberUpdatedState(onStandIn)
    LaunchedEffect(render, background, zoom, src, size, density, direction, dispatcher) {
        if (size.width <= 0 || size.height <= 0) return@LaunchedEffect
        // Nothing to show for this ground, and its stand-in has never been drawn: that first. A zoom
        // out brings a screenful of such cells at once, all over the same few coarse tiles, so a draw
        // or two puts a map under every one of them while they wait their turn.
        back?.takeIf { bitmap.value == null && render.rasterHolding(src) == null }?.let { (coarse, crop) ->
            if (coarse.rasterHolding(crop) != null) return@let
            coarse.rasterLock.withLock {
                if (coarse.rasterHolding(crop) == null) {
                    rasterTurns.draw(dispatcher) {
                        // As the level it was cut at, not this slot's: it is about to be enlarged, and
                        // roads as wide as this level's would come out several times wider still.
                        val levels = log2(1f / crop.width).roundToInt()
                        coarse.rasteriseWhole(
                            background, (zoom - levels).coerceAtLeast(0), size, density, direction, magnification()
                        )
                    }
                }
            }
            backDrawn()
        }
        snapshotFlow(magnification).collectLatest { magnified ->
            // Already drawn like this, by this slot or another: nothing to do.
            // The bitmap is at most MAX_RASTER_PX a side however big the slot is: an over-zoomed tile is
            // measured at its whole box, and at z16 on a phone that is ~2900 px square, 33 MB of bitmap
            // that takes a second to draw and a frame to upload. It is drawn scaled to the slot, a little
            // soft past that size.
            val scale = minOf(1f, MAX_RASTER_PX / maxOf(size.width, size.height).toFloat())
            val width = (size.width * scale).roundToInt().coerceAtLeast(1)
            val height = (size.height * scale).roundToInt().coerceAtLeast(1)
            while (true) {
                render.rasterOf(src)?.takeIf { it.fits(src, zoom, magnified, width, height) }?.let { drawn ->
                    // Drawn by another slot of this tile — most often the one this slot replaced, when
                    // its cell was rebuilt mid-render: that draw can't be stopped, and it hands the
                    // bitmap to the tile when it finishes. Taken as this slot's own, which redraws it:
                    // the tile's list is not state, so nothing else would, and this slot may already
                    // have drawn the land colour, left under the tile's names until the map moved.
                    // Holding it also keeps it on screen if the cache later lets go of a crop.
                    bitmap.value = drawn.image
                    return@collectLatest
                }
                // A slot that changes size is being zoomed, every frame, and a bitmap is drawn scaled to
                // the slot meanwhile: wait for the size to hold still before rasterising again, so a
                // pinch does not start a render per frame that the next frame cancels.
                // Counting this slot's own bitmap too, for a crop whose bitmap the tile has since let go.
                val settled = render.rasterOf(src) != null || bitmap.value != null
                if (settled) delay(RESIZE_SETTLE_MS.milliseconds)
                // One draw per tile at a time: a Compose `Path` builds its Skia path the first time it is
                // drawn, and two threads doing that to the same one (a re-render started while the last is
                // still running, as a zoom change does) close it under each other. A job that is still
                // waiting when its inputs change is cancelled before it ever draws.
                val drew = render.rasterLock.withLock {
                    // A bitmap for this crop landed while this job waited for the lock, most often the
                    // render this slot started at its previous size: go round, so it settles first.
                    if (!settled && render.rasterOf(src) != null) return@withLock false
                    rasterTurns.draw(dispatcher) {
                        // A part of a tile no bitmap of it holds yet — the first cell over a tile past
                        // the source's last level — draws the whole tile first, capped like any bitmap:
                        // every other cell over it then shows its part blurred while it waits its
                        // turn, rather than the land colour.
                        if (src != WholeTile && render.rasterHolding(src) == null) {
                            val whole = IntSize(
                                (size.width / src.width).roundToInt(), (size.height / src.height).roundToInt()
                            )
                            render.rasteriseWhole(background, zoom, whole, density, direction, magnified)
                        }
                        val image = ImageBitmap(width, height)
                        // The density scales with the bitmap, so widths in dp come out in proportion.
                        CanvasDrawScope().draw(
                            Density(density.density * scale, density.fontScale),
                            direction,
                            Canvas(image),
                            Size(width.toFloat(), height.toFloat())
                        ) {
                            drawRenderTile(render, background, zoom, src, magnified)
                        }
                        // Kept even if the slot has changed size since the draw began, as it does on
                        // every frame of a zoom: a draw cannot be stopped once it has started, and a
                        // bitmap a few pixels off is drawn scaled until the size settles. Handed over
                        // here rather than on return, which a cancelled job never reaches.
                        RasterCache.keep(render, TileRaster(src, zoom, magnified, image))
                        bitmap.value = image
                    }
                    true
                }
                if (drew) return@collectLatest
            }
        }
    }
    return bitmap
}

/** An ancestor standing in for a tile, and the part of it over that tile's ground. */
private data class StandInCrop(val tile: RenderTile, val src: Rect)

/** Draws the whole tile into a bitmap of [size], or as near as [MAX_RASTER_PX] allows, and keeps it. */
private suspend fun RenderTile.rasteriseWhole(
    background: Color,
    zoom: Int,
    size: IntSize,
    density: Density,
    direction: LayoutDirection,
    magnification: Float
) {
    val scale = minOf(1f, MAX_RASTER_PX / maxOf(size.width, size.height))
    val width = (size.width * scale).roundToInt().coerceAtLeast(1)
    val height = (size.height * scale).roundToInt().coerceAtLeast(1)
    val whole = ImageBitmap(width, height)
    CanvasDrawScope().draw(
        Density(density.density * scale, density.fontScale),
        direction,
        Canvas(whole),
        Size(width.toFloat(), height.toFloat())
    ) {
        drawRenderTile(this@rasteriseWhole, background, zoom, WholeTile, magnification)
    }
    RasterCache.keep(this, TileRaster(WholeTile, zoom, magnification, whole))
}

/** The default `cache`: see [VectorSlot]. A val, so every slot shares the one lambda. */
private val Cached: () -> Boolean = { true }

/** The default `magnification`: a layer that is not scaled up. Shared with [VectorLabels]. */
internal val Unmagnified: () -> Float = { 1f }

/** Everything the style paints or labels; the rest of the tile is never parsed into features. */
private val DRAWN_LAYERS = setOf(
    "landcover", "landuse", "park", "water", "waterway", "aeroway", "building", "boundary",
    "transportation", "transportation_casing", "place", "transportation_name"
)

/**
 * The layers a style asks for on top of [DRAWN_LAYERS]: each kind of name that is switched on
 * brings its layer, and one that is off leaves it undecoded — `poi` is far and away the densest
 * layer a tile has to offer, and nobody pays for it who does not want the names.
 */
private fun VectorStyle.decodedLayers(): Set<String> = buildSet {
    addAll(DRAWN_LAYERS)
    if (poiName.enabled) add(POI)
    if (waterName.enabled || riverName.enabled) add(WATER_NAME)
    if (peakName.enabled) add(MOUNTAIN_PEAK)
}

/**
 * The extra tags to resolve, by layer: `rank` for the two layers names are ordered by, and the
 * road tags for a style that reads them (see [VectorStyle.roadDetail]). Null when none are wanted.
 */
private fun VectorStyle.detailLayers(): Map<String, List<String>>? = buildMap {
    if (roadDetail != null) putAll(VectorStyle.DETAIL_LAYERS)
    if (poiName.enabled) put(POI, listOf(RANK_TAG))
    if (peakName.enabled) put(MOUNTAIN_PEAK, listOf(RANK_TAG))
}.ifEmpty { null }

/** The layers whose features carry a name worth drawing. */
private val LABELLED_LAYERS = setOf(
    "place", "transportation_name", "waterway", WATER_NAME, POI, MOUNTAIN_PEAK
)

private const val POI = "poi"
private const val WATER_NAME = "water_name"
private const val MOUNTAIN_PEAK = "mountain_peak"
private const val RANK_TAG = "rank"

/** What each layer is styled by — `class` for most, `admin_level` for boundaries. */
private val CLASS_LAYERS = VectorStyle.CLASS_AWARE_LAYERS + mapOf("place" to "class")

/**
 * A decoded tile: everything about it that drawing needs, and nothing that loading did.
 *
 * Nothing in it is written after it is built — [water] included, which is a `Path` only because
 * that is what a caller draws. Saying so is what lets [VectorSlot] and [VectorLabels] skip a
 * recomposition rather than rebuild their draw lambdas and invalidate a tile's drawing with them.
 */
@Immutable
class VectorTile internal constructor(
    internal val render: RenderTile,
    internal val labels: List<Label>,
    internal val background: Color,
    internal val ink: Color,
    internal val halo: Color,
    internal val waterInk: Color,
    /**
     * The tile's water as one path in `0..1` tile coordinates, or null where the tile is dry.
     *
     * Kept apart from the drawing because it answers a different question: not "what colour is
     * this" but "where does the land stop". A caller drawing something of its own over the sea — a
     * coverage overlay that should not cover it, say — needs the shape rather than the paint, and
     * reading it off the tile is what makes it the real coastline instead of an approximation.
     */
    val water: Path?,
    /** The zoom the tile was cut at — what a slot draws it as unless it says otherwise. */
    val zoom: Int
)

/**
 * What the tile has to say, in priority order, because a label that collides with one already
 * placed is dropped: places first, biggest first; then water bodies; then peaks and points of
 * interest, most important (lowest `rank`) first; then road names; then rivers.
 */
private fun labelsOf(layers: List<MvtLayer>, style: VectorStyle): List<Label> =
    placeLabels(layers, style).sortedByDescending { it.size } +
        (if (style.waterName.enabled) waterBodyLabels(layers, style.waterName.size) else emptyList()) +
        rankedLabels(layers, style) +
        (style.roadName?.let { lineLabels(layers, setOf("transportation_name"), it, water = false) }
            ?: emptyList()) +
        (if (style.riverName.enabled) {
            lineLabels(layers, setOf("waterway", WATER_NAME), style.riverName.size, water = true)
        } else {
            emptyList()
        })

private fun placeLabels(layers: List<MvtLayer>, style: VectorStyle): List<Label> = layers
    .filter { it.name == "place" }
    .flatMap { layer ->
        layer.features.mapNotNull { feature ->
            val size = style.place(feature.featureClass.orEmpty()) ?: return@mapNotNull null
            pointLabel(layer, feature, size, water = false)
        }
    }

/** A lake, sea or ocean: a name on a point, level however the map is turned. */
private fun waterBodyLabels(layers: List<MvtLayer>, size: Float): List<Label> = layers
    .filter { it.name == WATER_NAME }
    .flatMap { layer ->
        // Points only: `water_name` also carries river lines, which are named along their line.
        layer.features.filter { it.type == GeometryType.POINT }
            .mapNotNull { feature -> pointLabel(layer, feature, size, water = true) }
    }

/**
 * Peaks and points of interest together, most important first. `rank` is the tile's own ordering of
 * what it holds, lower being more important; a feature without one goes last. Capped, because a
 * city tile has thousands of points of interest and a tile only has room for a handful of names:
 * without the cap they would fill the label budget ahead of every road name.
 */
private fun rankedLabels(layers: List<MvtLayer>, style: VectorStyle): List<Label> {
    val ranked = ArrayList<Pair<Int, Label>>()
    for ([layerName, kind] in listOf(MOUNTAIN_PEAK to style.peakName, POI to style.poiName)) {
        if (!kind.enabled) continue
        layers.filter { it.name == layerName }.forEach { layer ->
            layer.features.filter { it.type == GeometryType.POINT }.forEach { feature ->
                val label = pointLabel(layer, feature, kind.size, water = false) ?: return@forEach
                ranked += (layer.detail(feature, RANK_TAG)?.toIntOrNull() ?: Int.MAX_VALUE) to label
            }
        }
    }
    return ranked.sortedBy { it.first }.take(RANKED_CAP).map { it.second }
}

/** A name on a feature's anchor point, as a fraction of its tile; null if it has no name or no point. */
private fun pointLabel(layer: MvtLayer, feature: MvtFeature, size: Float, water: Boolean): Label? {
    val anchor = feature.geometry.anchorVertex() ?: return null
    val text = feature.name?.takeIf { it.isNotEmpty() } ?: return null
    // As a fraction of the tile, so drawing them needs nothing but the tile's own box.
    return Label(
        feature.geometry.coords[2 * anchor].toFloat() / layer.extent,
        feature.geometry.coords[2 * anchor + 1].toFloat() / layer.extent,
        text,
        size,
        water = water
    )
}

/** How many peaks and points of interest one tile offers for placement. */
private const val RANKED_CAP = 32

/**
 * A road name sits along its road, so each one is given the straightest run of it in this tile:
 * the middle of that run to sit on, its angle to turn by, and its length, which is how the layout
 * knows whether the name fits. One label per name per tile — a road arrives in pieces, split
 * wherever a tag changes, and they are all the same road to a reader.
 *
 * Longest run first, so where two names compete the one with more road to stand on wins.
 */
private fun lineLabels(
    layers: List<MvtLayer>,
    layerNames: Set<String>,
    size: Float,
    water: Boolean
): List<Label> = layers
    .filter { it.name in layerNames }
    .flatMap { layer ->
        layer.features
            .filter { it.type == GeometryType.LINE && !it.name.isNullOrEmpty() }
            .groupBy { it.name!! }
            .mapNotNull { [name, pieces] ->
                val run = pieces.flatMap { it.geometry.parts() }.mapNotNull(::straightRun)
                    .maxByOrNull { it.length } ?: return@mapNotNull null
                if (!fits(name, size, run.length / layer.extent)) return@mapNotNull null
                Label(
                    x = run.midX / layer.extent,
                    y = run.midY / layer.extent,
                    text = name,
                    size = size,
                    turn = run.turn,
                    upright = false,
                    room = run.length / layer.extent,
                    water = water
                )
            }
    }
    .sortedByDescending { it.room }

/**
 * Whether a name of [size] could ever be drawn along a run [room] tiles long.
 *
 * The layout drops a road name that is wider than the straight road it has to sit on, and it can
 * only find that out by laying the words out. A city tile at z14 offers around five hundred names
 * and places a dozen of them, so nearly all of that text is measured to be thrown away — it was
 * the largest thing left on the UI thread during a pan.
 *
 * The test here needs no font: a tile is [TILE_DP] on screen at an integer zoom and twice that
 * between levels, and no glyph is narrower than about [NARROWEST_GLYPH] of its size. Both are
 * bounds in the generous direction, so a name that could be drawn at any zoom this tile is
 * stretched to still gets its chance; what goes is only what could never have fitted.
 */
private fun fits(name: String, size: Float, room: Float): Boolean =
    room * 2f * TILE_DP >= NARROWEST_GLYPH * size * name.length

/** What a tile measures on screen, in dp, at an integer zoom — the view's own constant. */
private const val TILE_DP = 256f

/**
 * The narrowest a glyph gets as a fraction of its font size, across the scripts a map carries.
 *
 * Shared with [VectorLabels], which applies the same bound a second time once it knows how big the
 * tile actually is on screen — see [couldFit].
 */
internal const val NARROWEST_GLYPH = 0.2f

/** The straightest stretch of a line: where a name can sit without following a bend. */
private class Run(val midX: Float, val midY: Float, val turn: Float, val length: Float)

/**
 * The longest run of [ring] that never strays more than [TURN] from the direction it set out in.
 * A road is drawn as dozens of short segments, so this is what stands in for "the straight part".
 */
private fun straightRun(ring: FloatArray): Run? {
    val points = ring.size / 2
    var best: Run? = null
    var start = 0

    for (point in 1..<points) {
        val heading = heading(ring, point - 1, point)
        val sofar = heading(ring, start, point)
        if (point - start > 1 && abs(wrapToPi(heading - sofar)) > TURN) {
            best = longer(best, runOf(ring, start, point - 1))
            start = point - 1
        }
    }
    return longer(best, runOf(ring, start, points - 1))
}

private const val TURN = 0.3f // radians, about 17 degrees

private fun heading(ring: FloatArray, from: Int, to: Int) =
    atan2(ring[2 * to + 1] - ring[2 * from + 1], ring[2 * to] - ring[2 * from])

private fun runOf(ring: FloatArray, from: Int, to: Int): Run? {
    if (to <= from) return null
    val dx = ring[2 * to] - ring[2 * from]
    val dy = ring[2 * to + 1] - ring[2 * from + 1]
    // Upside-down text is unreadable, so a run heading left is read as the same line heading right.
    val degrees = atan2(dy, dx) * 180f / PI.toFloat()
    return Run(
        midX = (ring[2 * from] + ring[2 * to]) / 2,
        midY = (ring[2 * from + 1] + ring[2 * to + 1]) / 2,
        turn = if (degrees > 90f) degrees - 180f else if (degrees < -90f) degrees + 180f else degrees,
        length = sqrt(dx * dx + dy * dy)
    )
}

private fun longer(a: Run?, b: Run?) = if (a == null || (b != null && b.length > a.length)) b else a


