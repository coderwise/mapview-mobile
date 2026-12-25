package com.coderwise.libs.mapview.tiles

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.coderwise.libs.mapview.LatLon
import com.coderwise.libs.mapview.MapCameraState
import com.coderwise.libs.mapview.MapState
import com.coderwise.libs.mapview.MapView
import com.coderwise.libs.mapview.TileKey
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The queue against a real [MapView], which is the only thing that can publish a window: the
 * queue's input is the window the view wants, and its output is what ends up in the slots.
 *
 * It works on real worker threads, so these wait on real time for what they expect to happen, with
 * a generous limit that is only ever reached when something is wrong.
 */
@OptIn(ExperimentalTestApi::class)
class TileQueueTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun stop() = scope.cancel()

    /** A 256 dp map at 1x, so a tile is one screen's width and a window is a handful of them. */
    private fun ComposeUiTest.show(camera: MapCameraState, state: MapState<*>, side: Dp = 256.dp) = setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f)) {
            MapView(camera, Modifier.size(side)) {
                layer(state) { Box(Modifier.fillMaxSize()) }
            }
        }
    }

    private fun ComposeUiTest.await(what: String, condition: () -> Boolean) {
        val started = TimeSource.Monotonic.markNow()
        while (!condition()) {
            check(started.elapsedNow() < 10.seconds) { "timed out waiting for $what" }
            waitForIdle()
            pause(10)
        }
    }

    /** Real time passing, for the queue's workers, which run off the test's own clock. */
    private fun pause(millis: Long) = runBlocking { delay(millis) }

    private fun MapState<*>.windowKeys() = window.keys

    @Test
    fun `every tile the window wants ends up in its slot`() = runComposeUiTest {
        val state = MapState<String>()
        TileQueue(scope, state) { "$it" }
        show(MapCameraState(zoom = 6f), state)

        await("the window to fill") {
            state.windowKeys().isNotEmpty() && state.windowKeys().all { state.peek(it) == "$it" }
        }
    }

    @Test
    fun `the tile nearest the middle of the screen is fetched first`() = runComposeUiTest {
        val state = MapState<String>()
        val order = mutableListOf<TileKey>()
        // One worker, so the order tiles are taken in is the order they are fetched in.
        TileQueue(scope, state, workers = 1) { key ->
            synchronized(order) { order += key }
            "$key"
        }
        show(MapCameraState(zoom = 6f), state)

        await("the window to fill") {
            state.windowKeys().isNotEmpty() && state.windowKeys().all { state.peek(it) != null }
        }
        val window = state.window
        val count = 1 shl window.z
        val centreX = (window.x.first + window.x.last) / 2f
        val centreY = (window.y.first + window.y.last) / 2f
        fun distance(key: TileKey): Float {
            val dx = abs(key.x - centreX).let { minOf(it, count - it) }
            val dy = abs(key.y - centreY)
            return dx * dx + dy * dy
        }
        val first = synchronized(order) { order.first() }
        assertEquals(window.keys.minOf(::distance), distance(first), "fetched $first first")
    }

    @Test
    fun `a tile that is already held is not fetched again`() = runComposeUiTest {
        val state = MapState<String>()
        val calls = mutableMapOf<TileKey, Int>()
        TileQueue(scope, state) { key ->
            synchronized(calls) { calls[key] = (calls[key] ?: 0) + 1 }
            "$key"
        }
        val camera = MapCameraState(zoom = 6f)
        show(camera, state)
        await("the window to fill") {
            state.windowKeys().isNotEmpty() && state.windowKeys().all { state.peek(it) != null }
        }
        val first = state.windowKeys()

        // Away and back: the window is published afresh, over tiles that are already held.
        runOnIdle { camera.moveTo(LatLon(0.0, 40.0), 6f) }
        await("the far window to fill") { state.windowKeys().none { it in first } && state.windowKeys().all { state.peek(it) != null } }
        runOnIdle { camera.moveTo(LatLon(0.0, 0.0), 6f) }
        await("the first window to be back") { state.windowKeys().toSet() == first.toSet() }
        pause(300)

        synchronized(calls) {
            first.forEach { assertEquals(1, calls[it], "$it was fetched ${calls[it]} times") }
        }
    }

    @Test
    fun `a tile that failed is not asked for again straight away`() = runComposeUiTest {
        val state = MapState<String>()
        val calls = mutableMapOf<TileKey, Int>()
        TileQueue(scope, state) { key ->
            synchronized(calls) { calls[key] = (calls[key] ?: 0) + 1 }
            null
        }
        val camera = MapCameraState(zoom = 6f)
        show(camera, state)
        await("every tile to have been tried") {
            val keys = state.windowKeys()
            keys.isNotEmpty() && synchronized(calls) { keys.all { calls[it] != null } }
        }
        val first = state.windowKeys()

        runOnIdle { camera.moveTo(LatLon(0.0, 40.0), 6f) }
        await("the far window to have been tried") {
            val keys = state.windowKeys()
            keys.none { it in first } && synchronized(calls) { keys.all { calls[it] != null } }
        }
        runOnIdle { camera.moveTo(LatLon(0.0, 0.0), 6f) }
        await("the first window to be back") { state.windowKeys().toSet() == first.toSet() }
        pause(300)

        synchronized(calls) {
            first.forEach { assertEquals(1, calls[it], "$it was tried ${calls[it]} times") }
        }
    }

    @Test
    fun `past its capacity the oldest tiles off the screen are let go`() = runComposeUiTest {
        val state = MapState<String>()
        val capacity = 2
        TileQueue(scope, state, capacity = capacity) { "$it" }
        val camera = MapCameraState(zoom = 6f)
        show(camera, state)
        await("the window to fill") {
            state.windowKeys().isNotEmpty() && state.windowKeys().all { state.peek(it) != null }
        }
        val first = state.windowKeys()
        assertTrue(first.size > capacity, "the test needs a window bigger than the capacity: ${first.size}")
        // The queue notes a tile as held just after it is stored; let the last of them be noted.
        pause(200)

        runOnIdle { camera.moveTo(LatLon(0.0, 40.0), 6f) }
        await("the far window to fill") {
            state.windowKeys().none { it in first } && state.windowKeys().all { state.peek(it) != null }
        }

        val left = first.count { state.peek(it) != null }
        assertTrue(left <= capacity, "$left of the old window's ${first.size} tiles are still held")
    }

    @Test
    fun `a tile fetched ahead of the screen goes before one that was shown`() = runComposeUiTest {
        // No level above this one, so what is held is what was shown and nothing is fetched ahead.
        val state = MapState<String>(zoomRange = 6..19)
        val camera = MapCameraState(zoom = 6f)
        show(camera, state)
        await("a window") { state.windowKeys().isNotEmpty() }
        val a = state.windowKeys()
        // Room for exactly the first window, so that holding anything else means giving some up.
        TileQueue(scope, state, capacity = a.size) { "$it" }
        await("the first window to fill") { a.all { state.peek(it) != null } }

        runOnIdle { camera.moveTo(LatLon(0.0, 40.0), 6f) }
        await("the second window to fill") {
            state.windowKeys().none { it in a } && state.windowKeys().all { state.peek(it) != null }
        }
        val b = state.windowKeys()
        pause(200)

        // Back over the first, which is all still held, so nothing is fetched: it is only shown.
        runOnIdle { camera.moveTo(LatLon(0.0, 0.0), 6f) }
        await("the first window to be back") { state.windowKeys().toSet() == a.toSet() }
        pause(300)

        // And away to a third. Fetched first but shown last, the first window outranks the second.
        runOnIdle { camera.moveTo(LatLon(0.0, 80.0), 6f) }
        await("the third window to fill") {
            state.windowKeys().none { it in a || it in b } && state.windowKeys().all { state.peek(it) != null }
        }

        assertTrue(a.all { state.peek(it) != null }, "the window shown last was let go")
        assertTrue(b.none { state.peek(it) != null }, "the window shown before it was kept")
    }

    @Test
    fun `tiles shown again are kept over tiles that were only fetched earlier`() = runComposeUiTest {
        // No level above this one, so what is held is what was shown and nothing is fetched ahead.
        val state = MapState<String>(zoomRange = 6..19)
        val camera = MapCameraState(zoom = 6f)
        show(camera, state)
        await("a window") { state.windowKeys().isNotEmpty() }
        val y = state.windowKeys()
        // One worker, so the tiles of a window land in the order they are taken in.
        TileQueue(scope, state, workers = 1, capacity = y.size) { "$it" }
        await("the first window to fill") { y.all { state.peek(it) != null } }
        pause(200)

        // One tile west: half the same ground and a column of it new. The columns the queue
        // fetched first are the western ones, so ground the screen still shows is the ground
        // that was fetched earliest. 360 degrees over 64 tiles.
        runOnIdle { camera.moveTo(LatLon(0.0, -360.0 / 64), 6f) }
        await("the shifted window to fill") {
            state.windowKeys().toSet() != y.toSet() && state.windowKeys().all { state.peek(it) != null }
        }
        val x = state.windowKeys()
        assertEquals(y.size, x.size, "the test needs two windows of one size")
        assertTrue(x.any { it in y } && y.any { it !in x }, "the windows should overlap, not match")
        pause(200)

        // Far away: everything held is now off screen, and only the capacity of it can stay.
        runOnIdle { camera.moveTo(LatLon(0.0, 80.0), 6f) }
        await("the far window") { state.windowKeys().none { it in x || it in y } }
        pause(300)

        // What the last window showed stays, including the part it shared with the first, which
        // was fetched long before the part that is new. Only what it stopped showing goes.
        assertTrue(x.all { state.peek(it) != null }, "tiles shown last were let go: ${x.filter { state.peek(it) == null }}")
        assertTrue((y - x.toSet()).none { state.peek(it) != null }, "tiles no longer shown were kept")
    }

    @Test
    fun `nothing on screen is let go however small the capacity`() = runComposeUiTest {
        val state = MapState<String>()
        TileQueue(scope, state, capacity = 1) { "$it" }
        show(MapCameraState(zoom = 6f), state)
        await("the window to fill") {
            state.windowKeys().isNotEmpty() && state.windowKeys().all { state.peek(it) != null }
        }
        pause(300)
        assertTrue(state.windowKeys().all { state.peek(it) != null })
    }

    @Test
    fun `past the source's last level, the tiles of that level under the window are fetched and nothing deeper`() =
        runComposeUiTest {
            val state = MapState<String>(zoomRange = 0..8)
            val fetched = mutableListOf<TileKey>()
            TileQueue(scope, state, sourceMaxZoom = 6) { key ->
                synchronized(fetched) { fetched += key }
                "$key"
            }
            show(MapCameraState(zoom = 8f), state)

            await("the source tiles under the window to fill") {
                val window = state.windowKeys()
                window.isNotEmpty() && window.all { state.peek(TileKey(6, it.x shr 2, it.y shr 2)) != null }
            }
            assertEquals(8, state.window.z)
            // Long enough for the next-door levels to have been started if they were going to be.
            pause(600)
            val deepest = synchronized(fetched) { fetched.maxOf { it.z } }
            assertEquals(6, deepest, "deepest level fetched")
        }

    @Test
    fun `at the source's last level, the level below is not fetched ahead`() = runComposeUiTest {
        val state = MapState<String>(zoomRange = 0..8)
        val fetched = mutableListOf<TileKey>()
        TileQueue(scope, state, sourceMaxZoom = 6) { key ->
            synchronized(fetched) { fetched += key }
            "$key"
        }
        show(MapCameraState(zoom = 6f), state)

        await("the window to fill") {
            state.windowKeys().isNotEmpty() && state.windowKeys().all { state.peek(it) != null }
        }
        pause(600)
        val deepest = synchronized(fetched) { fetched.maxOf { it.z } }
        assertEquals(6, deepest, "deepest level fetched")
    }

    @Test
    fun `the ring ahead is fetched, and only after everything on screen`() = runComposeUiTest {
        val state = MapState<String>(ahead = 1)
        val order = mutableListOf<TileKey>()
        // One worker, so the order tiles are taken in is the order they are fetched in.
        TileQueue(scope, state, workers = 1) { key ->
            synchronized(order) { order += key }
            "$key"
        }
        show(MapCameraState(zoom = 6f), state)

        await("the window and the ring to fill") {
            val ring = state.window.grown(1).keys
            ring.isNotEmpty() && ring.all { state.peek(it) != null }
        }
        val onScreen = state.windowKeys().toSet()
        val ring = state.window.grown(1).keys.filter { it !in onScreen }.toSet()
        val fetched = synchronized(order) { order.toList() }
        val lastOnScreen = fetched.indexOfLast { it in onScreen }
        val firstAhead = fetched.indexOfFirst { it in ring }
        assertTrue(ring.isNotEmpty() && firstAhead > lastOnScreen, "ring fetched before the screen: $fetched")
    }

    /** A map at rest until nothing more is fetched, and then a source that has stopped answering. */
    private fun ComposeUiTest.restThenCutOff(camera: MapCameraState): MapState<String> {
        val state = MapState<String>()
        val cutOff = AtomicBoolean()
        val fetched = AtomicInteger()
        TileQueue(scope, state) { key ->
            if (cutOff.get()) awaitCancellation()
            fetched.incrementAndGet()
            "$key"
        }
        // Wide enough that the parents of what is on screen are not the whole of the level above.
        show(camera, state, side = 1000.dp)
        await("the window to fill") {
            state.windowKeys().isNotEmpty() && state.windowKeys().all { state.peek(it) != null }
        }
        var before = -1
        await("the queue to go quiet") {
            val now = fetched.get()
            (now == before).also { before = now; if (!it) pause(600) }
        }
        cutOff.set(true)
        return state
    }

    @Test
    fun `a zoom out one level finds its whole screen already fetched`() = runComposeUiTest {
        val camera = MapCameraState(zoom = 6f)
        val state = restThenCutOff(camera)

        runOnIdle { camera.moveTo(camera.center, 5f) }
        await("the window above") { state.window.z == 5 }
        val missing = state.windowKeys().filter { state.peek(it) == null }
        assertTrue(missing.isEmpty(), "not fetched ahead: $missing")
    }

    @Test
    fun `a zoom out several levels has a coarse tile under every cell`() = runComposeUiTest {
        val camera = MapCameraState(zoom = 6f)
        val state = restThenCutOff(camera)

        for (z in 5 downTo 3) {
            runOnIdle { camera.moveTo(camera.center, z.toFloat()) }
            await("level $z") { state.window.z == z }
            val blank = state.windowKeys().filter { key ->
                (0..key.z).none { up -> state.peek(TileKey(key.z - up, key.x shr up, key.y shr up)) != null }
            }
            assertTrue(blank.isEmpty(), "nothing to draw at level $z: $blank")
        }
    }
}
