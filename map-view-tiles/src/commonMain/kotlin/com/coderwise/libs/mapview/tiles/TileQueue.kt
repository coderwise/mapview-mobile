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
            soon.clear()
            // Past the source's last level a zoom either way lands on the tiles already wanted.
            if (deeper == 0) nextDoor(window).forEachIndexed { rank, key -> if (worth(key)) soon[key] = rank }
            pending = wanted.size
            moved = TimeSource.Monotonic.markNow()
            lastZ = window.z
        }
        evict(onScreen + ahead)

        work.trySend(Unit)
    }

    /**
     * The tiles a zoom is about to want: the parents of the window, which is what a pinch outwards
     * lands on, and the children of its middle, which is what a pinch inwards lands on. In the
     * order the last zoom suggests — whichever way the map was going, it is probably still going.
     *
     * Parents are few and cover the whole screen; children are four per tile, so only the middle
     * of the screen is worth taking, which is the part a zoom keeps.
     */
    private fun nextDoor(window: TileWindow): List<TileKey> {
        if (window.keys.isEmpty()) return emptyList()
        val parents = if (window.z - 1 >= state.zoomRange.first) {
            window.keys.map { TileKey(it.z - 1, it.x shr 1, it.y shr 1) }.distinct()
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
     * The most useful outstanding tile: nearest the centre of what is on screen, and only then —
     * with workers to spare and the map standing still — one the next zoom will want.
     */
    private suspend fun take(): TileKey? = lock.withLock {
        wanted.minByOrNull { it.value }?.key?.let { best ->
            wanted.remove(best)
            loading += best
            return@withLock best
        }
        if (loadingSoon.size >= maxOf(1, workers / 2)) return@withLock null
        if (moved.elapsedNow() < SETTLE) return@withLock null
        val best = soon.minByOrNull { it.value }?.key ?: return@withLock null
        soon.remove(best)
        loadingSoon += best
        best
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

        /** Added to a distance from the centre to put a tile of the ring ahead after every one on screen. */
        const val AHEAD = 1 shl 24
    }
}
