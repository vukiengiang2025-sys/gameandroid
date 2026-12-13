package com.example.core.rendering

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTimeTrackerTest {

    @Test
    fun `computes accurate P50 P95 P99 percentiles and wraps ring buffer cleanly`() {
        val tracker = FrameTimeTracker(capacity = 100)

        // Feed 150 samples (1..150 ms) so ring buffer wraps and keeps latest 100 samples (51..150 ms)
        for (i in 1..150) {
            tracker.recordSampleMs(
                frameTimeMs = i.toFloat(),
                cpuSubmitMs = 1.25f,
                gpuFrameMs = -1f
            )
        }

        assertEquals(100, tracker.sampleCount)
        assertEquals(1.25f, tracker.lastCpuSubmitMs, 1e-6f)
        assertEquals(-1f, tracker.lastGpuFrameMs, 1e-6f)

        // Sorted range is 51f..150f (indices 0..99)
        // P50 rank = (99 * 0.50).toInt() = 49 -> 51 + 49 = 100
        // P95 rank = (99 * 0.95).toInt() = 94 -> 51 + 94 = 145
        // P99 rank = (99 * 0.99).toInt() = 98 -> 51 + 98 = 149
        assertEquals(100f, tracker.p50FrameMs, 1e-3f)
        assertEquals(145f, tracker.p95FrameMs, 1e-3f)
        assertEquals(149f, tracker.p99FrameMs, 1e-3f)
        assertTrue(tracker.currentFps > 0f)
    }
}
