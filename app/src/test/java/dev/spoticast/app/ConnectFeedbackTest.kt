package dev.spoticast.app

import dev.spoticast.app.ui.components.ConnectFeedbackEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ConnectFeedbackTest {

    @Test
    fun synthesizesForwardAndReverseBassSweepsWithCleanEnds() {
        val fwd = ConnectFeedbackEngine.synthesizeBassSweep(durationMs = 500, reverse = false)
        val rev = ConnectFeedbackEngine.synthesizeBassSweep(durationMs = 500, reverse = true)

        assertEquals(44100, fwd.size) // 0.5s * 44100Hz * 2ch
        assertEquals(44100, rev.size)

        // Attack & release should start and end near silence (zero click)
        assertTrue(abs(fwd[0].toInt()) < 100)
        assertTrue(abs(fwd.last().toInt()) < 400)
        assertTrue(abs(rev[0].toInt()) < 100)
        assertTrue(abs(rev.last().toInt()) < 400)

        // Peak amplitude should be strong and audible without overflowing Short range
        val fwdPeak = fwd.maxOf { abs(it.toInt()) }
        val revPeak = rev.maxOf { abs(it.toInt()) }
        assertTrue("Forward peak too quiet: $fwdPeak", fwdPeak > 15_000)
        assertTrue("Reverse peak too quiet: $revPeak", revPeak > 15_000)
    }
}
