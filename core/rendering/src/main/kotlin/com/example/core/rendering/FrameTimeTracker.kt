package com.example.core.rendering

/**
 * Zero-allocation circular frame-time tracker that computes P50, P95, and P99 percentiles
 * using preallocated primitive arrays.
 */
class FrameTimeTracker(
    val capacity: Int = DEFAULT_CAPACITY
) {
    init {
        require(capacity > 0) { "FrameTimeTracker capacity must be positive, got $capacity" }
    }

    private val ringBuffer: FloatArray = FloatArray(capacity)
    private val scratchSort: FloatArray = FloatArray(capacity)

    private var writeIndex: Int = 0
    private var lastFrameTimestampNs: Long = 0L

    var sampleCount: Int = 0
        private set
    var lastFrameTimeMs: Float = 0f
        private set
    var lastCpuSubmitMs: Float = 0f
        private set
    var lastGpuFrameMs: Float = -1f
        private set
    var p50FrameMs: Float = 0f
        private set
    var p95FrameMs: Float = 0f
        private set
    var p99FrameMs: Float = 0f
        private set
    var currentFps: Float = 0f
        private set

    fun reset() {
        writeIndex = 0
        sampleCount = 0
        lastFrameTimestampNs = 0L
        lastFrameTimeMs = 0f
        lastCpuSubmitMs = 0f
        lastGpuFrameMs = -1f
        p50FrameMs = 0f
        p95FrameMs = 0f
        p99FrameMs = 0f
        currentFps = 0f
    }

    /**
     * Records a completed frame interval using an explicit monotonic timestamp in nanoseconds.
     */
    fun recordFrame(
        frameTimestampNs: Long,
        cpuSubmitMs: Float,
        gpuFrameMs: Float = -1f
    ) {
        lastCpuSubmitMs = cpuSubmitMs
        lastGpuFrameMs = gpuFrameMs

        if (lastFrameTimestampNs == 0L) {
            lastFrameTimestampNs = frameTimestampNs
            return
        }

        val deltaNs = frameTimestampNs - lastFrameTimestampNs
        lastFrameTimestampNs = frameTimestampNs
        if (deltaNs <= 0L) {
            return
        }

        val frameMs = deltaNs / 1_000_000f
        recordSampleMs(frameMs, cpuSubmitMs, gpuFrameMs)
    }

    /**
     * Records a pre-measured frame duration in milliseconds directly into the ring buffer.
     * Useful for deterministic benchmarking and unit verification.
     */
    fun recordSampleMs(
        frameTimeMs: Float,
        cpuSubmitMs: Float = 0f,
        gpuFrameMs: Float = -1f
    ) {
        if (frameTimeMs.isNaN() || frameTimeMs <= 0f) return

        lastFrameTimeMs = frameTimeMs
        lastCpuSubmitMs = cpuSubmitMs
        lastGpuFrameMs = gpuFrameMs

        ringBuffer[writeIndex] = frameTimeMs
        writeIndex++
        if (writeIndex >= capacity) {
            writeIndex = 0
        }
        if (sampleCount < capacity) {
            sampleCount++
        }

        computePercentilesAndFps()
    }

    private fun computePercentilesAndFps() {
        val count = sampleCount
        if (count <= 0) return

        var sumMs = 0f
        for (i in 0 until count) {
            val v = ringBuffer[i]
            scratchSort[i] = v
            sumMs += v
        }

        // In-place insertion sort over <= capacity (240) primitives; zero allocations.
        for (i in 1 until count) {
            val key = scratchSort[i]
            var j = i - 1
            while (j >= 0 && scratchSort[j] > key) {
                scratchSort[j + 1] = scratchSort[j]
                j--
            }
            scratchSort[j + 1] = key
        }

        p50FrameMs = percentileFromSorted(count, 0.50f)
        p95FrameMs = percentileFromSorted(count, 0.95f)
        p99FrameMs = percentileFromSorted(count, 0.99f)

        val avgMs = sumMs / count.toFloat()
        currentFps = if (avgMs > 0f) 1000f / avgMs else 0f
    }

    private fun percentileFromSorted(count: Int, fraction: Float): Float {
        if (count == 1) return scratchSort[0]
        val rank = ((count - 1) * fraction).toInt().coerceIn(0, count - 1)
        return scratchSort[rank]
    }

    companion object {
        const val DEFAULT_CAPACITY = 240
    }
}
