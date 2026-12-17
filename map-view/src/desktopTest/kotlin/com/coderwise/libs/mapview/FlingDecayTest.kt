package com.coderwise.libs.mapview

import androidx.compose.animation.core.DecayAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A fling coasts to rest along the line of the throw, without a jump on its last frame.
 *
 * Decaying x and y as independent axes gives each its own duration: the one thrown slower than the
 * threshold stops first, and on the last frame snaps to a different place. Issue #2.
 */
class FlingDecayTest {

    /** 16 ms per frame, like a 60 Hz display. */
    private class SixtyHz : MonotonicFrameClock {
        private var now = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            now += 16_000_000L
            return onFrame(now)
        }
    }

    private fun steps(throwing: Offset): List<Offset> {
        val out = mutableListOf<Offset>()
        runBlocking(SixtyHz()) {
            flingBy(throwing, flingDecay()) { dx, dy ->
                out += Offset(dx, dy)
            }
        }
        return out
    }

    @Test
    fun `the last frame is no bigger than the one before it`() {
        val s = steps(Offset(-2500f, -120f))
        val last = hypot(s.last().x, s.last().y)
        val before = hypot(s[s.size - 2].x, s[s.size - 2].y)
        assertTrue(last <= before + 1e-3f, "last step $last px after $before px")
    }

    @Test
    fun `every frame moves along the direction of the throw`() {
        val throwing = Offset(-2500f, -120f)
        val want = throwing.y / throwing.x
        for (step in steps(throwing)) {
            if (abs(step.x) < 1e-3f) continue
            assertEquals(want, step.y / step.x, 1e-3f, "step $step")
        }
    }

    @Test
    fun `a throw travels as far as the decay says, however it is aimed`() {
        for (throwing in listOf(Offset(0f, 2000f), Offset(-2500f, -120f), Offset(900f, 900f))) {
            val total = steps(throwing).fold(Offset.Zero) { a, b -> a + b }
            val speed = throwing.getDistance()
            val want = DecayAnimation(flingDecay(), Float.VectorConverter, 0f, speed).targetValue
            assertEquals(want, hypot(total.x, total.y), 0.5f, "throw $throwing")
        }
    }
}
