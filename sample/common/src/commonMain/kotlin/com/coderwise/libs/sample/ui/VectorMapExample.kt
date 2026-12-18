package com.coderwise.libs.sample.ui

import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.coderwise.libs.mapview.LatLon
import com.coderwise.libs.mapview.LocalTileAhead
import com.coderwise.libs.mapview.LocalTileMagnification
import com.coderwise.libs.mapview.MapCameraState
import com.coderwise.libs.mapview.MapState
import com.coderwise.libs.mapview.MapView
import com.coderwise.libs.mapview.TileKey
import com.coderwise.libs.mapview.ZOOM_LIMITS
import com.coderwise.libs.mapview.flyTo
import com.coderwise.libs.sample.cache.CacheMode
import com.coderwise.libs.sample.cache.MemoryTileStore
import com.coderwise.libs.sample.cache.cached
import com.coderwise.libs.sample.controls.Attribution
import com.coderwise.libs.sample.controls.NorthButton
import com.coderwise.libs.sample.controls.ScaleBar
import com.coderwise.libs.sample.controls.ZoomButtons
import com.coderwise.libs.sample.controls.turnTo
import com.coderwise.libs.sample.perf.CountingSlotTracer
import com.coderwise.libs.sample.perf.FrameStats
import com.coderwise.libs.sample.perf.RecordFrames
import com.coderwise.libs.sample.perf.rememberFrameStats
import com.coderwise.libs.sample.perf.runPanScript
import com.coderwise.libs.sample.perf.runRestScript
import com.coderwise.libs.sample.perf.runZoomScript
import com.coderwise.libs.mapview.geojson.Feature
import com.coderwise.libs.mapview.geojson.FeatureCollection
import com.coderwise.libs.mapview.geojson.GeoJson
import com.coderwise.libs.mapview.geojson.GeoJsonStyle
import com.coderwise.libs.mapview.geojson.Geometry
import com.coderwise.libs.mapview.geojson.parseGeoJson
import com.coderwise.libs.mapview.mapGestures
import com.coderwise.libs.mapview.onTileGrid
import com.coderwise.libs.mapview.rememberMapCameraState
import com.coderwise.libs.mapview.tiles.rememberTileState
import com.coderwise.libs.mapview.tiles.shown
import com.coderwise.libs.mapview.tiles.standIn
import com.coderwise.libs.mapview.tiles.vector.MapFeature
import com.coderwise.libs.mapview.tiles.vector.VectorLabels
import com.coderwise.libs.mapview.tiles.vector.LocalVectorSlotTracer
import com.coderwise.libs.mapview.tiles.vector.VectorSlot
import com.coderwise.libs.mapview.tiles.vector.VectorStyle
import com.coderwise.libs.mapview.tiles.vector.VectorTile
import com.coderwise.libs.mapview.tiles.vector.decodeVectorTile
import com.coderwise.libs.mapview.tiles.vector.featuresAt
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.floor

/**
 * The vector tile slot: the same `MapView` and the same `TileQueue` as the raster example, with a
 * slot that draws decoded geometry instead of a bitmap.
 *
 * Three things a vector tile can do that a picture of a map cannot, all of them on screen here:
 *
 * - **It knows what it is drawing.** Tap the map and `featuresAt` says what is under the finger —
 *   the building, the road and its name, the wood, the lake — read from the same data the map is
 *   drawn from rather than from a second lookup service.
 * - **Names are text, and they follow the map.** Place names stay level however the map is turned;
 *   a road name lies along the straightest run of its road.
 * - **It carries the app's own shapes.** `GeoJson` draws landmarks that only appear from
 *   zoom 15; tapping one names it.
 *
 * Buildings are outlined from zoom 15, where one is big enough for its own edge to separate it
 * from the building it abuts.
 */
@Composable
internal fun VectorMapExample() {
    val camera = rememberMapCameraState(center = LatLon(51.5074, -0.1278), zoom = 14f)
    val scope = rememberCoroutineScope()
    // One style for the whole map, held still: it is baked into a decoded tile's paths, so a style
    // rebuilt per composition would re-decode every tile on screen every frame.
    val style = remember { VectorStyle() }

    val http = remember { HttpClient() }
    DisposableEffect(http) { onDispose { http.close() } }
    // The bytes go through a cache first, which is the whole of what `:map-view-cache` is: a
    // function in front of the function the queue is given. Memory here because this sample runs
    // in the browser too; an app with a file system gives `cached` a `FileTileStore` instead.
    val tileBytes = remember(http) {
        cached(MemoryTileStore(), source = "openfreemap", mode = CacheMode.CacheFirst) { key ->
            vectorTileBytes(http, key)
        }
    }
    // Slots and the queue that fills them in one call — the raster example wires the same two up
    // by hand, which is worth reading once. Tiles only to 14, where OpenFreeMap's planet tiles stop;
    // the grid goes on dividing past it, and each deeper cell draws its part of the z14 tile.
    val tiles = rememberTileState(
        zoomRange = 0..(SOURCE_MAX_ZOOM + OVERZOOM_LEVELS),
        capacity = 64,
        sourceMaxZoom = SOURCE_MAX_ZOOM,
        // A ring of tiles past the screen's edge, fetched and drawn ahead of a pan.
        ahead = 1
    ) { key ->
        vectorTile(tileBytes, key, style)
    }
    // The camera stops a few levels past the source's last, which pinch, double tap and the buttons
    // all honour, and the buttons turn themselves off there.
    LaunchedEffect(camera) {
        camera.zoomRange = ZOOM_LIMITS.start..(SOURCE_MAX_ZOOM + OVERZOOM_LEVELS).toFloat()
    }

    VectorMapContent(camera, tiles, scope) { at ->
        // What the tile says is under the finger. The bytes are asked for again rather than kept:
        // this runs on a tap, not on a frame, and the tile is in the cache by now.
        val bytes = tileBytes(at.tile) ?: return@VectorMapContent emptyList()
        withContext(Dispatchers.Default) {
            featuresAt(bytes, at.x, at.y, radius = PRESS_RADIUS)
        }
    }
}

@Composable
private fun VectorMapContent(
    camera: MapCameraState,
    tiles: MapState<VectorTile>,
    scope: kotlinx.coroutines.CoroutineScope,
    identify: suspend (Press) -> List<MapFeature>
) {
    var devTools by remember { mutableStateOf(false) }
    var recordFrames by remember { mutableStateOf(false) }
    var bitmapTiles by remember { mutableStateOf(true) }
    val frameStats = rememberFrameStats("vector-map")
    val slotTracer = remember { CountingSlotTracer() }
    var found by remember { mutableStateOf<List<MapFeature>?>(null) }
    var geoPicked by remember { mutableStateOf<String?>(null) }
    // Parsed once: the text is the app's to fetch, and `GeoJson` projects the result once more.
    val geo = remember { parseGeoJson(SAMPLE_GEOJSON) }
    val landmarks = remember(geo) { geo.only<Geometry.Point>() }
    // What the slots resolve widths and zoom gates against. From the camera rather than from the
    // tile, because the tile stops where the source does — OpenFreeMap's planet build stops at 14,
    // so a z17 cell draws part of a z14 tile, and a road asked to grow past z14 never would. Derived,
    // so a pinch reaches the slots when it crosses a level and not sixty times a second.
    val viewZoom by remember(camera) { derivedStateOf { floor(camera.zoom).toInt() } }

    Box(
        Modifier.fillMaxSize().mapGestures(camera) { at ->
            found = null
            geoPicked = null
            scope.launch { found = identify(at.pressOn(camera.zoom)) }
        }
    ) {
        // The slots report how each drew while Dev and Bitmap tiles are on, to stdout, a line per 60 draws.
        CompositionLocalProvider(LocalVectorSlotTracer provides if (devTools && bitmapTiles) slotTracer else null) {
            MapView(camera, Modifier.fillMaxSize()) {
                layer(tiles) { key ->
                    tiles.shown(key)?.let {
                        // A tile that has arrived is not drawn until its bitmap is: its parent's picture
                        // stands in meanwhile.
                        val back = tiles.standIn(key)
                        VectorSlot(
                            it.content, it.src, viewZoom,
                            magnification = LocalTileMagnification.current,
                            rasterize = bitmapTiles,
                            ground = key,
                            standIn = back?.content,
                            standInSrc = back?.src ?: Rect(0f, 0f, 1f, 1f)
                        )
                    }
                }
                // Names in a layer of their own, over every tile: a name sits where its town is, which
                // is as often as not across a seam. None for the ring of tiles drawn ahead off screen:
                // laying their text out for every level a zoom crosses took frames from the map.
                layer(tiles) { key ->
                    if (!LocalTileAhead.current) tiles.shown(key)?.let {
                        VectorLabels(
                            tile = it.content,
                            src = it.src,
                            bearing = camera.bearing,
                            // Past z16 on a dense screen the layer is scaled up, and so would the names be,
                            // as the roads would above.
                            magnification = LocalTileMagnification.current
                        )
                    }
                }
                // Points of the app's own over the map. Tapping one picks it, and the tap goes no further:
                // the feature card only answers for taps that missed it.
                overlay {
                    // Gated by zoom: not drawn, and not tappable, until the map is zoomed in this far.
                    GeoJson(
                        landmarks,
                        style = GeoJsonStyle(pointColor = Color(0xFFEF6C00), pointRadius = 7.dp),
                        minZoom = 15f,
                        onFeatureClick = { geoPicked = it.label(); found = null }
                    )
                }
            }
        }

        MapControls(camera)

        Row(
            // Scrolls: five chips are wider than a phone, and a chip that is squeezed to fit is one
            // that cannot be tapped.
            Modifier.align(Alignment.TopStart).fillMaxWidth()
                .horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 76.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Dev flag: off by default, so the sample is unchanged unless asked.
            // Tucked behind one chip so the screen stays clean for a screenshot or a recording.
            MapChip(
                selected = devTools,
                onClick = { devTools = !devTools; if (!devTools) { recordFrames = false; bitmapTiles = true } },
                label = { Text("Dev") }
            )
            if (devTools) {
                MapChip(
                    selected = recordFrames,
                    onClick = { recordFrames = !recordFrames; frameStats.reset() },
                    label = { Text("Frame stats") }
                )
                // Draw each tile as one cached bitmap instead of replaying its paths.
                MapChip(
                    selected = bitmapTiles,
                    onClick = { bitmapTiles = !bitmapTiles },
                    label = { Text("Bitmap tiles") }
                )
            }
            if (recordFrames) {
                MapChip(
                    selected = frameStats.scripted,
                    onClick = { scope.launch { runPanScript(camera, frameStats) } },
                    label = { Text("Run pan script") }
                )
                MapChip(
                    selected = frameStats.scripted,
                    onClick = { scope.launch { runZoomScript(camera, frameStats) } },
                    label = { Text("Run zoom script") }
                )
                MapChip(
                    selected = frameStats.scripted,
                    onClick = { scope.launch { runRestScript(camera, frameStats) } },
                    label = { Text("Run rest script") }
                )
            }
        }
        RecordFrames(camera, frameStats, recordFrames)
        if (recordFrames) {
            val lines = FrameStats.kinds.mapNotNull { kind ->
                frameStats.summaries[kind]?.let { "$kind  $it" }
            }
            if (lines.isNotEmpty()) {
                Text(
                    lines.joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        // Below the chip row, at the start: the top end holds the north button.
                        .align(Alignment.TopStart)
                        .padding(start = 12.dp, top = 124.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f))
                        .padding(8.dp)
                )
            }
        }

        found?.let { features ->
            FeatureCard(features, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 72.dp))
        }
        geoPicked?.let { label ->
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp, bottom = 72.dp)
                    .floating(14.dp)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.95f))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }

        // OpenFreeMap serves OpenStreetMap data, and asks for both to be credited.
        Attribution(
            "© OpenFreeMap © OpenStreetMap contributors",
            Modifier.align(Alignment.BottomEnd).padding(8.dp)
        )
    }
}

/**
 * The zoom buttons, a north button that is only there while the map is turned (two fingers twist
 * it) and a scale bar, each handed what it shows and told what a press does.
 *
 * A composable of its own so that the camera is read here: a pan or a pinch recomposes these three
 * and leaves the map alone.
 */
@Composable
private fun BoxScope.MapControls(camera: MapCameraState) {
    val scope = rememberCoroutineScope()
    // One flight at a time: a press while the last is still flying takes over from where the camera
    // is. The camera holds itself to its zoomRange, so a flight past the end stops there.
    val flights = remember { MutatorMutex() }
    fun zoomBy(levels: Float) {
        scope.launch { flights.mutate { camera.flyTo(camera.center, camera.zoom + levels) } }
    }

    ZoomButtons(
        onZoomIn = { zoomBy(1f) },
        onZoomOut = { zoomBy(-1f) },
        modifier = Modifier.align(Alignment.CenterEnd).padding(12.dp).floating(14.dp),
        canZoomIn = camera.zoom < camera.zoomRange.endInclusive,
        canZoomOut = camera.zoom > camera.zoomRange.start
    )
    NorthButton(
        bearing = camera.bearing,
        onClick = { scope.launch { camera.turnTo(0f) } },
        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).floating(50.dp)
    )
    ScaleBar(camera.metersPerDp, Modifier.align(Alignment.BottomStart).padding(12.dp), background = Color.White.copy(alpha = 0.9f))
}

/** The features of [this] whose geometry is a [G]: one layer's worth, to be drawn in one style. */
private inline fun <reified G : Geometry> FeatureCollection.only() =
    FeatureCollection(features.filter { it.geometry is G })

private fun Feature.label() =
    "${properties["kind"] ?: "feature"}: ${properties["name"] ?: id ?: "—"}"

/** What a tap turned up, in the order the query ranks it: most specific thing first. */
@Composable
private fun FeatureCard(features: List<MapFeature>, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .widthIn(max = 280.dp)
            .floating(14.dp)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.95f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (features.isEmpty()) {
            Text("nothing here", style = MaterialTheme.typography.labelMedium)
            return@Column
        }
        features.forEach { feature ->
            val what = feature.name ?: feature.featureClass ?: "—"
            Text(
                "${feature.kind.name.lowercase()}: $what",
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

/** A press, as the tile it landed in and where in that tile it landed. */
private class Press(val tile: TileKey, val x: Float, val y: Float)

/**
 * Where a tap falls, in the terms the query asks for: the vector module knows nothing about the
 * world a tile was cut from, so turning a coordinate into a tile and a fraction of it is the
 * caller's half of the bargain.
 */
private fun LatLon.pressOn(zoom: Float): Press {
    val z = floor(zoom).toInt().coerceIn(0, 14)
    val (x, y) = onTileGrid(z.toDouble())
    val count = 1 shl z
    return Press(
        tile = TileKey(z, x.toInt().mod(count), y.toInt().coerceIn(0, count - 1)),
        x = (x - floor(x)).toFloat(),
        y = (y - floor(y)).toFloat()
    )
}

private suspend fun vectorTile(
    tileBytes: suspend (TileKey) -> ByteArray?,
    key: TileKey,
    style: VectorStyle
): VectorTile? {
    val bytes = tileBytes(key) ?: return null
    // Tens of milliseconds a tile -- a protobuf parse plus a few thousand path segments -- and
    // `decodeVectorTile` takes itself off the frame-drawing thread, so there is nothing to wrap.
    return decodeVectorTile(key.z, bytes, style)
}

/**
 * One tile of OpenFreeMap's planet build — OpenStreetMap data, free, no key. The dated path is a
 * release; read a current one from https://tiles.openfreemap.org/planet when this goes stale.
 */
private suspend fun vectorTileBytes(http: HttpClient, key: TileKey): ByteArray? = runCatching {
    val response = http.get("$OPENFREEMAP/${key.z}/${key.x}/${key.y}.pbf")
    if (!response.status.isSuccess()) return@runCatching null
    response.readRawBytes().takeIf { it.isNotEmpty() }
}.getOrNull()

private const val OPENFREEMAP = "https://tiles.openfreemap.org/planet/20260906_080001_pt"

/** The deepest level OpenFreeMap's planet tiles have. */
private const val SOURCE_MAX_ZOOM = 14

/**
 * How far past [SOURCE_MAX_ZOOM] the camera goes. Past it the grid keeps dividing and each cell
 * draws its own part of the z14 tile over it, so roads stay sharp; the source has no more detail
 * to give, so four levels is as far as it is worth going.
 */
private const val OVERZOOM_LEVELS = 4

/**
 * How wide a press is, as a fraction of a tile. A finger is not pixel-exact and a road is a few
 * metres wide, so a line has to be catchable by one; an area answers by containment and ignores it.
 */
private const val PRESS_RADIUS = 0.01f

/**
 * GeoJSON as an app would hold it: three landmarks. A position is longitude first, which is
 * GeoJSON's order and not `LatLon`'s.
 */
private const val SAMPLE_GEOJSON = """
{"type":"FeatureCollection","features":[
  {"type":"Feature","id":"big-ben","properties":{"kind":"landmark","name":"Big Ben"},
   "geometry":{"type":"Point","coordinates":[-0.1246,51.5007]}},
  {"type":"Feature","id":"palace","properties":{"kind":"landmark","name":"Buckingham Palace"},
   "geometry":{"type":"Point","coordinates":[-0.1419,51.5014]}},
  {"type":"Feature","id":"abbey","properties":{"kind":"landmark","name":"Westminster Abbey"},
   "geometry":{"type":"Point","coordinates":[-0.1273,51.4994]}}
]}
"""
