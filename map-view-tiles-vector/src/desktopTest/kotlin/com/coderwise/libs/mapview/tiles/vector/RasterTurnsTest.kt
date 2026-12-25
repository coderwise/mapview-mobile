package com.coderwise.libs.mapview.tiles.vector

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals

/** Tiles taking turns on one thread, as in a browser, with the frames sent by hand. */
class RasterTurnsTest {

    private val clock = BroadcastFrameClock()
    private val turns = RasterTurns(perFrame = 2)
    private val drawn = mutableListOf<Int>()

    private fun CoroutineScope.ask(tiles: Int): List<Job> {
        val here = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        return List(tiles) { tile -> launch(clock) { turns.draw(here) { drawn += tile } } }
    }

    private suspend fun settle() = repeat(20) { yield() }

    private suspend fun frame() {
        clock.sendFrame(0L)
        settle()
    }

    @Test
    fun `two tiles start a frame and the rest wait for the next`() = runBlocking {
        ask(5)
        settle()
        assertEquals(listOf(0, 1), drawn)
        frame()
        assertEquals(listOf(0, 1, 2, 3), drawn)
        frame()
        assertEquals(listOf(0, 1, 2, 3, 4), drawn)
    }

    @Test
    fun `a tile that leaves while it waits is not drawn and gives up its turn`() = runBlocking {
        val jobs = ask(5)
        settle()
        jobs[2].cancelAndJoin()
        settle()
        frame()
        assertEquals(listOf(0, 1, 3, 4), drawn)
    }
}
