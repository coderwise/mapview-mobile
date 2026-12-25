package com.coderwise.libs.mapview.tiles

import androidx.compose.runtime.snapshotFlow
import com.coderwise.libs.mapview.MapState
import com.coderwise.libs.mapview.TileKey
import com.coderwise.libs.mapview.TileWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Fills a [MapState]'s slots, and is the only thing in the app that fetches.
 *
 * [scope] is what the queue lives as long as, and [T] is whatever [fetch] returns —
 * the bytes off the wire, or a decoded tile if the decoding belongs upstream of the view. Where a
 * tile comes from and what it costs to make, blocking dispatcher and all, is [fetch]'s business;
 * the queue only decides which tile is worth having next, and how many to keep.
 *
 * The workers and the bookkeeping run on [Dispatchers.Default] whatever [scope] is given, so that
 * a queue on a composition's scope does not do its thinking on the UI thread. [fetch] is called
 * from there and is free to go wherever it likes.
 *
 * A real queue rather than a coroutine per tile: the view publishes the window it wants, this
 * replaces its want-list with that window, and a fixed set of workers takes the most useful tile
 * still outstanding — nearest the middle of the screen first. Tiles that leave the window are
 * dropped from the list before anyone starts them, so a fling costs nothing but the tiles you land
 * on. Failures wait [RETRY_AFTER] before they are worth trying again.
 *
 * **What is on screen always wins.** A second, lower list holds the zoom level either side of the
 * window, so that a pinch has something to show the moment it starts. Those are only ever taken
 * when nothing on screen is outstanding, and never with more than half the workers, so a tile the
 * user is looking at never queues behind one they might look at. They are also not started until
 * the window has held still for [SETTLE]: while the map is moving, every worker is on tiles that
 * are already on screen.
 *
 * **There is always something underneath.** A handful of coarse tiles, a few levels up and wide
 * enough for the map to zoom out over, load beside the tiles on screen, on no more than half the
 * workers, and wait for no stillness. One of them covers what would take dozens of others. A
 * cell with nothing of its own then draws its part of one, blurred, instead of a gap; those on
 * screen now are not evicted.
 *
 * **Nothing deeper than [sourceMaxZoom] is fetched.** A window past it wants the source's deepest
 * tiles under it instead, and its cells draw their part of those: see [shown].
 */
class TileQueue<T>(
    private val scope: CoroutineScope,
    private val state: MapState<T>,
    private val workers: Int = 4,
    private val capacity: Int = 256,
    private val sourceMaxZoom: Int = state.zoomRange.last,
    private val fetch: suspend (TileKey) -> T?
) {
    private val lock = Mutex()
    private val wanted = LinkedHashMap<TileKey, Int>() // key -> distance from the centre
    private val soon = LinkedHashMap<TileKey, Int>() // a zoom level away, wanted only when idle
    private val under = LinkedHashMap<TileKey, Int>() // coarse, to stand in: wanted before [soon]
    private val loading = mutableSetOf<TileKey>()
    private val loadingSoon = mutableSetOf<TileKey>()
    private val failedAt = mutableMapOf<TileKey, TimeMark>()
    // Tile -> when it was last shown, as a count: the lowest goes first. A tile fetched ahead of
    // the screen has not been shown yet, so it is 0 and goes before anything that has been.
    private val held = LinkedHashMap<TileKey, Long>()
    private var shown = 0L
    private val work = Channel<Unit>(Channel.CONFLATED)
    private var moved: TimeMark = TimeSource.Monotonic.markNow()
    private var lastZ = -1

    /** What the workers are doing, for anyone who wants to show it. Tiles on screen, not ahead. */
    var pending: Int = 0
        private set
    var loaded: Int = 0
        private set

    init {
        // Off the caller's dispatcher, deliberately. A queue handed a composition's scope runs on
        // the UI dispatcher, which on Android delivers at the top of a frame — so every window the
        // view publishes, every tile that lands and every worker that resumes was landing on the
        // UI thread in front of that frame's measure and draw. Panning publishes a window each
        // time the grid crosses a tile, which is where the hitch was.
        //
        // What this does not move is [fetch]: it is called from here, so it starts on a worker,
        // but where it does its work is its own business, as the class doc says.
        scope.launch(Dispatchers.Default) { snapshotFlow { state.window }.collect { want(it) } }
        repeat(workers) { scope.launch(Dispatchers.Default) { work() } }
    }

    private suspend fun want(window: TileWindow) {
        // Past the source's last level, the tiles of that level under the window: a cell there
        // draws its part of one.
        val deeper = (window.z - sourceMaxZoom).coerceAtLeast(0)
        fun TileWindow.sourceKeys() = if (deeper == 0) keys else keys.map { it.ancestor(deeper) }.distinct()
        val keys = window.sourceKeys()
        // The ring the view draws ahead of a pan: wanted too, but after everything on screen.
        val onScreen = keys.toSet()
        val ahead = window.grown(state.ahead).sourceKeys().filter { it !in onScreen }
        val span = (1 shl deeper).toFloat()
        val centreX = (window.x.first + window.x.last + 1) / (2f * span) - 0.5f
        val centreY = (window.y.first + window.y.last + 1) / (2f * span) - 0.5f
        val count = 1 shl (window.z - deeper)
        val coarse = underneath(window)

        lock.withLock {
            // Whatever is on screen has just been shown. Panning back and forth over the same
            // ground then keeps that ground, instead of evicting the tiles that were fetched first
            // however recently they were looked at.
            (keys + ahead).forEach { key -> if (key in held) held[key] = ++shown }
            wanted.clear()
            fun distance(key: TileKey): Int {
                val dx = abs(key.x - centreX).let { minOf(it, count - it) }
                val dy = abs(key.y - centreY)
                return (dx * dx + dy * dy).toInt()
            }
            keys.forEach { key -> if (worth(key)) wanted[key] = distance(key) }
            ahead.forEach { key -> if (worth(key)) wanted[key] = AHEAD + distance(key) }
            under.clear()
            coarse.forEachIndexed { rank, key -> if (worth(key) && key !in wanted) under[key] = rank }
            soon.clear()
            nextDoor(window).forEachIndexed { rank, key ->
                if (worth(key) && key !in wanted && key !in under) soon[key] = rank
            }
            pending = wanted.size
            moved = TimeSource.Monotonic.markNow()
            lastZ = window.z
        }
        // A cell still waiting for its tile is drawing its part of whichever of these is here.
        val standingIn = keys.flatMap { key -> (1..minOf(STAND_IN_LEVELS, key.z)).map { key.ancestor(it) } }
        evict(onScreen + ahead + standingIn + coarse)

        work.trySend(Unit)
    }

    /**
     * The tiles a zoom is about to want: the level above over all the ground a zoom outwards brings
     * on screen, and the children of the window's middle, which is what a pinch inwards lands on.
     * In the order the last zoom suggests — whichever way the map was going, it is probably still
     * going.
     *
     * A zoom out one level shows twice the ground each way, so the parents of what is on screen are
     * only the middle quarter of it. They come first, the ground around them after. Children are four
     * per tile, so only the middle of the screen is worth taking, which is the part a zoom keeps.
     */
    private fun nextDoor(window: TileWindow): List<TileKey> {
        if (window.keys.isEmpty()) return emptyList()
        val parents = if (window.z - 1 >= state.zoomRange.first) {
            val wider = window.zoomedOut(1)
            val middle = window.at(window.z - 1).toSet()
            val (first, around) = wider.keys.partition { it in middle }
            (first + around).map { it.ancestor((it.z - sourceMaxZoom).coerceAtLeast(0)) }.distinct()
        } else {
            emptyList()
        }
        val children = if (window.z + 1 <= minOf(state.zoomRange.last, sourceMaxZoom)) {
            val middleX = (window.x.first + window.x.last) / 2
            val middleY = (window.y.first + window.y.last) / 2
            val count = 1 shl (window.z + 1)
            (0..1).flatMap { dy ->
                (0..1).map { dx ->
                    TileKey(window.z + 1, (middleX * 2 + dx).mod(count), middleY * 2 + dy)
                }
            }
        } else {
            emptyList()
        }
        return if (window.z > lastZ) children + parents else parents + children
    }

    /** The coarse tiles over the ground of a zoom out by [UNDER_ZOOM_OUT] levels: a handful. */
    private fun underneath(window: TileWindow): List<TileKey> {
        if (window.keys.isEmpty()) return emptyList()
        val out = minOf(UNDER_ZOOM_OUT, window.z - state.zoomRange.first)
        val level = (minOf(window.z - out, sourceMaxZoom) - UNDER_LEVELS).coerceAtLeast(state.zoomRange.first)
        return window.zoomedOut(out).at(minOf(level, window.z - out))
    }

    /** What this window becomes [levels] further out about its middle: as many tiles, more ground. */
    private fun TileWindow.zoomedOut(levels: Int): TileWindow {
        fun IntRange.out(): IntRange {
            val half = count() / 2f
            val middle = (first + last + 1) / 2f / (1 shl levels)
            return floor(middle - half).toInt()..<ceil(middle + half).toInt()
        }
        val rows = y.out()
        val last = (1 shl (z - levels)) - 1
        return TileWindow(z - levels, x.out(), rows.first.coerceAtLeast(0)..rows.last.coerceAtMost(last))
    }

    /** The tiles of [level], this window's or a coarser one, over it. */
    private fun TileWindow.at(level: Int): List<TileKey> = keys.map { it.ancestor(z - level) }.distinct()

    private fun TileKey.ancestor(up: Int) = TileKey(z - up, x shr up, y shr up)

    private fun worth(key: TileKey) =
        state.peek(key) == null && key !in loading && key !in loadingSoon && !recentlyFailed(key)

    private suspend fun work() {
        while (true) {
            val key = take()
            if (key == null) {
                // Nothing to do, or nothing worth starting yet: SETTLE is the only wait here, and
                // a window change wakes the channel long before it is up.
                if (waiting()) delay(SETTLE / 2) else work.receive()
                continue
            }
            val tile = runCatching { fetch(key) }.getOrNull()
            var ahead = false
            lock.withLock {
                ahead = key in loadingSoon
                loading -= key
                loadingSoon -= key
                if (tile == null) failedAt[key] = TimeSource.Monotonic.markNow() else loaded++
                pending = wanted.size
            }
            if (tile != null) {
                state.put(key, tile)
                lock.withLock { held[key] = if (ahead) 0L else ++shown }
            }
            work.trySend(Unit)
        }
    }

    /** True when there is work held back only by [SETTLE], and so worth waking up for. */
    private suspend fun waiting() = lock.withLock { wanted.isEmpty() && soon.isNotEmpty() }

    /**
     * Slots are kept well past the window — panning back should not refetch — but not forever.
     * Least recently on screen first — a tile fetched ahead and never shown before any that was —
     * and never anything on screen. [capacity] is worth lowering when [T] is a decoded tile rather
     * than its bytes, because a decoded tile is far bigger.
     */
    private suspend fun evict(visible: Set<TileKey>) = lock.withLock {
        while (held.size > capacity) {
            val oldest = held.entries.filter { it.key !in visible }.minByOrNull { it.value }?.key ?: break
            held -= oldest
            state.forget(oldest)
        }
    }

    /**
     * The most useful outstanding tile: a coarse one to go underneath while half the workers are
     * free of those, then the nearest to the centre of what is on screen, and only then — with
     * workers to spare and the map standing still — one the next zoom will want.
     */
    private suspend fun take(): TileKey? = lock.withLock {
        if (loadingSoon.size < workers / 2) takeUnder()?.let { return@withLock it }
        wanted.minByOrNull { it.value }?.key?.let { best ->
            wanted.remove(best)
            loading += best
            return@withLock best
        }
        if (loadingSoon.size >= maxOf(1, workers / 2)) return@withLock null
        takeUnder()?.let { return@withLock it }
        if (moved.elapsedNow() < SETTLE) return@withLock null
        val best = soon.minByOrNull { it.value }?.key ?: return@withLock null
        soon.remove(best)
        loadingSoon += best
        best
    }

    /** The next coarse tile, marked as loading. Called with [lock] held. */
    private fun takeUnder(): TileKey? = under.minByOrNull { it.value }?.key?.also { best ->
        under.remove(best)
        loadingSoon += best
    }

    private fun recentlyFailed(key: TileKey): Boolean {
        val at = failedAt[key] ?: return false
        if (at.elapsedNow() < RETRY_AFTER) return true
        failedAt.remove(key)
        return false
    }

    private companion object {
        val RETRY_AFTER = 10.seconds

        /** How long the map has to hold still before a tile nobody is looking at is worth a request. */
        val SETTLE = 250.milliseconds

        /** How many levels of zooming out the coarse tiles reach over, and how far above that they are. */
        const val UNDER_ZOOM_OUT = 3
        const val UNDER_LEVELS = 2

        /** Added to a distance from the centre to put a tile of the ring ahead after every one on screen. */
        const val AHEAD = 1 shl 24
    }
}
