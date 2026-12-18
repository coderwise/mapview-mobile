package com.coderwise.libs.mapview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class TileWindowTest {

    @Test
    fun `a window grown by one has a tile more on every side`() {
        val grown = TileWindow(10, 500..503, 300..302).grown(1)
        assertEquals(TileWindow(10, 499..504, 299..303), grown)
        assertEquals(6 * 5, grown.keys.size)
    }

    @Test
    fun `the poles still end a grown window`() {
        // z3 has rows 0 to 7.
        assertEquals(0..7, TileWindow(3, 2..4, 0..7).grown(2).y)
    }

    @Test
    fun `a grown window's columns wrap round the world`() {
        val keys = TileWindow(3, 0..1, 4..4).grown(1).keys
        assertEquals(setOf(7, 0, 1, 2), keys.map { it.x }.toSet())
    }

    @Test
    fun `growing by nothing or growing nothing is the same window`() {
        val window = TileWindow(10, 500..503, 300..302)
        assertSame(window, window.grown(0))
        assertSame(TileWindow.Empty, TileWindow.Empty.grown(1))
    }
}
