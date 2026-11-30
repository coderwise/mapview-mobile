package com.coderwise.libs.sample.perf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import com.coderwise.libs.mapview.LatLon
import com.coderwise.libs.mapview.MapCameraState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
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
    private val deltas = ArrayList<Double>()

    /** The summary of everything since the last [reset], or null before the first frame. */
    var summary by mutableStateOf<FrameSummary?>(null)
        private set

    /** A [runPanScript] pass is moving the camera, which counts as the map being in use. */
    var scripted by mutableStateOf(false)
        internal set

    internal fun add(ms: Double) {
        deltas += ms
    }

    internal fun publish(print: Boolean) {
        summary = summarize(deltas)
        if (print) summary?.let { println("[frame-stats] $label $it") }
    }

    fun reset() {
        deltas.clear()
        summary = null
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
            while (true) {
                val now = androidx.compose.runtime.withFrameNanos { it }
                if (previous >= 0) {
                    val ms = (now - previous) / 1_000_000.0
                    if (ms < GAP_MS) stats.add(ms)
                    // The card follows the pan a few times a second, not on every frame.
                    if (++sinceStats % 15 == 0) stats.publish(print = false)
                }
                previous = now
            }
        }
    }
}

private const val SCRIPT_SECONDS = 10.0

/** About one z14 tile (0.022 degrees of longitude) every half second. */
private const val SCRIPT_DEGREES_PER_SECOND = 0.044

/**
 * The same pan every time, so two platforms (or two builds) can be compared: a warm-up pass that
 * fills the tile cache and decodes what it passes over, then a recorded pass over the same ground.
 * The camera is moved by elapsed frame time, not per frame, so a slow platform covers the same
 * ground and has to draw the same tiles, just in fewer frames.
 *
 * Prints one `[frame-stats]` line when the recorded pass ends. [stats] is reset first.
 */
suspend fun runPanScript(
    camera: MapCameraState,
    stats: FrameStats,
    start: LatLon = LatLon(51.5074, -0.1278),
    zoom: Float = 14f,
    degreesPerSecond: Double = SCRIPT_DEGREES_PER_SECOND
) {
    suspend fun pass(record: Boolean) {
        camera.moveTo(start, zoom)
        if (record) {
            stats.reset()
            stats.scripted = true
        }
        val t0 = withFrameNanos { it }
        while (true) {
            val t = (withFrameNanos { it } - t0) / 1e9
            if (t >= SCRIPT_SECONDS) break
            camera.moveTo(
                LatLon(start.lat + 0.004 * sin(t * 0.6), start.lon + degreesPerSecond * t),
                zoom
            )
        }
        stats.scripted = false
    }
    try {
        println("[frame-stats] pan script: warm-up")
        pass(record = false)
        // Let the last tiles land before the pass that counts.
        delay(1500)
        println("[frame-stats] pan script: recording")
        pass(record = true)
    } finally {
        stats.scripted = false
    }
}

/** A [FrameStats] for the life of the composition. */
@Composable
fun rememberFrameStats(label: String): FrameStats = remember(label) { FrameStats(label) }
