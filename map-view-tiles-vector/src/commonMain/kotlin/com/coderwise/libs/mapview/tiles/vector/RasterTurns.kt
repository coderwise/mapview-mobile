package com.coderwise.libs.mapview.tiles.vector

import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Lets no more than [perFrame] tiles start drawing into their bitmaps in one frame.
 *
 * A zoom into a new level asks for some twenty tiles at once, tens of milliseconds each. In a
 * browser every dispatcher is the UI thread, which ran them back to back: the map stood still for
 * up to a second. With real threads to draw on, two a frame is about what they keep up with anyway.
 */
internal class RasterTurns(private val perFrame: Int) {

    private val turn = Mutex()

    /** How many have started since the last frame waited for. Read and written in [turn]. */
    private var started = 0

    /**
     * Runs [draw], one tile's drawing, on [dispatcher] when its turn comes. Only the start waits:
     * the drawing runs side by side as [dispatcher] allows. A tile whose slot goes while it waits
     * is cancelled and never drawn.
     */
    suspend fun <T> draw(dispatcher: CoroutineDispatcher, draw: suspend () -> T): T {
        turn.withLock {
            if (started == perFrame) {
                withFrameNanos { }
                started = 0
            }
            started++
        }
        return withContext(dispatcher) { draw() }
    }
}

/** The turns every tile takes: shared by all maps, as the threads that draw them are. */
internal val rasterTurns = RasterTurns(perFrame = 2)
