package com.coderwise.libs.sample.perf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import com.coderwise.libs.mapview.LatLon
import com.coderwise.libs.mapview.MapCameraState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Frame intervals longer than this are not a janky frame but a gap (a pause, a stalled app). */
private const val GAP_MS = 1000.0

/** A frame later than this missed its slot on a 60 Hz display. */
const val JANK_MS = 20.0

/** What a run of frames looked like. Times are the gap between one frame and the one before. */
data class FrameSummary(
    val frames: Int,
    val p50: Double,
    val p90: Double,
    val p99: Double,
    val worst: Double,
    val jankyPercent: Double
) {
    override fun toString() =
        "frames=$frames p50=${p50.fmt()}ms p90=${p90.fmt()}ms p99=${p99.fmt()}ms " +
            "worst=${worst.fmt()}ms janky=${jankyPercent.fmt()}%"
}

private fun Double.fmt(): String = (kotlin.math.round(this * 10) / 10).toString()

/**
 * Frame times recorded while the user has hold of the map (a drag, a pinch or the fling after
 * one), so idle time never dilutes them. Frame time is the interval between two frame callbacks,
 * which grows whenever anything on the main thread — composition, layout, draw — runs long.
 *
 * Not a profiler: it says *that* a pan was slow and by how much, which is what makes two platforms
 * comparable, not *why*. It prints one line to stdout each time an interaction ends, so a
 * scripted run can be read from the log.
 */
@Stable
class FrameStats(private val label: String) {
    private val deltas = HashMap<String, ArrayList<Double>>()

    /**
     * The summary of everything since the last [reset], by what the camera was doing in the frame:
     * [PAN] (it moved or turned), [ZOOM] (its zoom changed) or [REST] (nothing changed, yet a frame
     * was asked for). Kept apart because the three cost differently: a zoom resizes every tile.
     */
    val summaries = mutableStateMapOf<String, FrameSummary>()

    /** A [runPanScript] pass is moving the camera, which counts as the map being in use. */
    var scripted by mutableStateOf(false)
        internal set

    internal fun add(kind: String, ms: Double) {
        deltas.getOrPut(kind) { ArrayList() } += ms
    }

    internal fun publish(print: Boolean) {
        for ((kind, values) in deltas) {
            val summary = summarize(values) ?: continue
            summaries[kind] = summary
            if (print) println("[frame-stats] $label $kind $summary")
        }
    }

    /** Forgets one kind (a script about to record it), or all of them. */
    fun reset(kind: String? = null) {
        if (kind == null) {
            deltas.clear()
            summaries.clear()
        } else {
            deltas.remove(kind)
            summaries.remove(kind)
        }
    }

    private fun summarize(values: List<Double>): FrameSummary? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        fun at(p: Double) = sorted[((sorted.size - 1) * p).toInt()]
        return FrameSummary(
            frames = sorted.size,
            p50 = at(0.50),
            p90 = at(0.90),
            p99 = at(0.99),
            worst = sorted.last(),
            jankyPercent = sorted.count { it > JANK_MS } * 100.0 / sorted.size
        )
    }

    companion object {
        const val PAN = "pan"
        const val ZOOM = "zoom"
        const val REST = "rest"
        val kinds = listOf(PAN, ZOOM, REST)
    }
}

/**
 * Records frame intervals into [stats] while [camera] is being interacted with, and nothing the
 * rest of the time: no frame callback is requested while the map is idle, so a map that is not
 * being touched is not kept redrawing by the recorder.
 */
@Composable
fun RecordFrames(camera: MapCameraState, stats: FrameStats, enabled: Boolean) {
    LaunchedEffect(camera, stats, enabled) {
        if (!enabled) return@LaunchedEffect
        snapshotFlow { camera.isInteracting || stats.scripted }.collectLatest { interacting ->
            if (!interacting) {
                stats.publish(print = true)
                return@collectLatest
            }
            var previous = -1L
            var sinceStats = 0
            var lastZoom = camera.zoom
            var lastCenter = camera.center
            var lastBearing = camera.bearing
            while (true) {
                val now = androidx.compose.runtime.withFrameNanos { it }
                if (previous >= 0) {
                    val ms = (now - previous) / 1_000_000.0
                    // What the camera did since the last frame says which gesture this frame belongs to.
                    val kind = when {
                        camera.zoom != lastZoom -> FrameStats.ZOOM
                        camera.center != lastCenter || camera.bearing != lastBearing -> FrameStats.PAN
                        else -> FrameStats.REST
                    }
                    if (ms < GAP_MS) stats.add(kind, ms)
                    // The card follows the pan a few times a second, not on every frame.
                    if (++sinceStats % 15 == 0) stats.publish(print = false)
                }
                previous = now
                lastZoom = camera.zoom
                lastCenter = camera.center
                lastBearing = camera.bearing
            }
        }
    }
}

private const val SCRIPT_SECONDS = 10.0

/** The zoom and rest scripts are shorter: a zoom is two levels in and back, so four seconds is enough. */
private const val SHORT_SCRIPT_SECONDS = 4.0

/** About one z14 tile (0.022 degrees of longitude) every half second. */
private const val SCRIPT_DEGREES_PER_SECOND = 0.044

/**
 * The shared shape of a script: a warm-up pass that fills the tile cache and decodes what it passes
 * over, then a recorded pass over the same ground. The camera is moved by elapsed frame time, not
 * per frame, so a slow platform covers the same ground and has to draw the same tiles, just in
 * fewer frames. [move] is called every frame with the seconds elapsed.
 *
 * Prints one `[frame-stats]` line when the recorded pass ends. [stats] is reset first.
 */
private suspend fun runScript(
    name: String,
    camera: MapCameraState,
    stats: FrameStats,
    start: LatLon,
    zoom: Float,
    seconds: Double,
    kind: String,
    move: (t: Double) -> Unit
) {
    suspend fun pass(record: Boolean) {
        camera.moveTo(start, zoom)
        if (record) {
            stats.reset(kind)
            stats.scripted = true
        }
        val t0 = withFrameNanos { it }
        while (true) {
            val t = (withFrameNanos { it } - t0) / 1e9
            if (t >= seconds) break
            move(t)
        }
        stats.scripted = false
    }
    try {
        println("[frame-stats] $name script: warm-up")
        pass(record = false)
        // Let the last tiles land before the pass that counts.
        delay(1500)
        println("[frame-stats] $name script: recording")
        pass(record = true)
    } finally {
        stats.scripted = false
    }
}

/**
 * The same pan every time, so two platforms (or two builds) can be compared: east for half the
 * script and back west for the other half.
 *
 * Out and back so the ground fits the sample's tile cache (64 decoded tiles). A pan straight east
 * for the whole script crossed more tiles than that, so by the recorded pass the first ones had
 * been evicted and decoded again, and 14% of its draws were tiles with no bitmap yet. That measured
 * the cache, not the drawing.
 */
suspend fun runPanScript(
    camera: MapCameraState,
    stats: FrameStats,
    start: LatLon = LatLon(51.5074, -0.1278),
    zoom: Float = 14f,
    degreesPerSecond: Double = SCRIPT_DEGREES_PER_SECOND
) = runScript("pan", camera, stats, start, zoom, SCRIPT_SECONDS, FrameStats.PAN) { t ->
    val east = if (t < SCRIPT_SECONDS / 2) t else SCRIPT_SECONDS - t
    camera.moveTo(LatLon(start.lat + 0.004 * sin(t * 0.6), start.lon + degreesPerSecond * east), zoom)
}

/** Two levels in and back over four seconds, around [start]: a zoom is where every tile changes size. */
suspend fun runZoomScript(
    camera: MapCameraState,
    stats: FrameStats,
    start: LatLon = LatLon(51.5074, -0.1278),
    zoom: Float = 12f
) = runScript("zoom", camera, stats, start, zoom, SHORT_SCRIPT_SECONDS, FrameStats.ZOOM) { t ->
    camera.moveTo(start, zoom + (1 - cos(2 * PI * t / SHORT_SCRIPT_SECONDS)).toFloat())
}

/** Nothing moves, but a frame is requested anyway: what a tile costs when it is only drawn again. */
suspend fun runRestScript(
    camera: MapCameraState,
    stats: FrameStats,
    start: LatLon = LatLon(51.5074, -0.1278),
    zoom: Float = 14f
) = runScript("rest", camera, stats, start, zoom, SHORT_SCRIPT_SECONDS, FrameStats.REST) { }

/** A [FrameStats] for the life of the composition. */
@Composable
fun rememberFrameStats(label: String): FrameStats = remember(label) { FrameStats(label) }
