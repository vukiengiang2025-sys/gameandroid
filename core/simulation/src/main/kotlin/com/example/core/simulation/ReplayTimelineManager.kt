package com.example.core.simulation

import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.StateSnapshot

/**
 * Optional zero-allocation hook for gameplay modes (such as SandboxMode) to store and restore
 * mode-specific state (wells, portals, tool cooldowns) synchronized with StateSnapshot ring slots.
 */
interface ReplayMetadataDelegate {
    fun onCaptureSlot(slotIndex: Int)
    fun onRestoreSlot(slotIndex: Int)
}

/**
 * Preallocated circular input event log recording user creation gestures alongside simulation time.
 */
class InputEventLog(val capacity: Int = DEFAULT_CAPACITY) {
    init {
        require(capacity > 0) { "InputEventLog capacity must be positive" }
    }

    val timestampsSec = FloatArray(capacity)
    val eventTypes = ByteArray(capacity)
    val x1 = FloatArray(capacity)
    val y1 = FloatArray(capacity)
    val x2 = FloatArray(capacity)
    val y2 = FloatArray(capacity)
    val paramValue = FloatArray(capacity)

    var writeCursor: Int = 0
        private set
    var count: Int = 0
        private set
    var totalRecorded: Long = 0L
        private set

    fun record(
        timestampSec: Float,
        eventType: Byte,
        x1Val: Float = 0f,
        y1Val: Float = 0f,
        x2Val: Float = 0f,
        y2Val: Float = 0f,
        paramVal: Float = 0f
    ) {
        val idx = writeCursor
        timestampsSec[idx] = timestampSec
        eventTypes[idx] = eventType
        x1[idx] = x1Val
        y1[idx] = y1Val
        x2[idx] = x2Val
        y2[idx] = y2Val
        paramValue[idx] = paramVal
        writeCursor = (idx + 1) % capacity
        if (count < capacity) count++
        totalRecorded++
    }

    fun clear() {
        writeCursor = 0
        count = 0
        totalRecorded = 0L
    }

    companion object {
        const val DEFAULT_CAPACITY = 512
        const val EVENT_SPAWN: Byte = 1
        const val EVENT_DRAW_WALL: Byte = 2
        const val EVENT_UNDO_WALL: Byte = 3
        const val EVENT_CLEAR_WALLS: Byte = 4
        const val EVENT_ADD_WELL: Byte = 5
        const val EVENT_SET_PORTAL: Byte = 6
        const val EVENT_PARAM_CHANGE: Byte = 7
    }
}

/**
 * Ring-buffer Exact State Replay manager storing periodic StateSnapshots (default 15 x 2s = 30s)
 * and user InputEventLog entries. Zero heap allocations during capture and scrub/restore.
 */
class ReplayTimelineManager(
    maxParticles: Int = ParticleData.DEFAULT_MAX_PARTICLES,
    typeCount: Int = ParticleData.DEFAULT_TYPE_COUNT,
    maxColliders: Int = 64,
    val maxSnapshots: Int = DEFAULT_MAX_SNAPSHOTS,
    val snapshotIntervalSec: Float = DEFAULT_SNAPSHOT_INTERVAL_SEC
) {
    init {
        require(maxSnapshots > 0) { "maxSnapshots must be positive" }
        require(snapshotIntervalSec > 0f) { "snapshotIntervalSec must be positive" }
    }

    private val snapshots: Array<StateSnapshot> = Array(maxSnapshots) {
        StateSnapshot(maxParticles = maxParticles, typeCount = typeCount, maxColliders = maxColliders)
    }
    private val snapshotTimesSec = FloatArray(maxSnapshots)

    val inputEventLog = InputEventLog()

    var metadataDelegate: ReplayMetadataDelegate? = null

    var isPaused: Boolean = false
    var playbackSpeed: Float = 1.0f

    var simTimeSec: Float = 0f
        private set
    private var timeSinceCaptureSec: Float = 0f

    private var headSlot: Int = 0
    var capturedCount: Int = 0
        private set
    var activeTimelineIndex: Int = 0
        private set

    fun reset(world: PhysicsWorld) {
        simTimeSec = 0f
        timeSinceCaptureSec = 0f
        headSlot = 0
        capturedCount = 0
        activeTimelineIndex = 0
        isPaused = false
        inputEventLog.clear()
        captureNow(world)
    }

    fun captureNow(world: PhysicsWorld): Int {
        if (capturedCount > 0 && activeTimelineIndex < capturedCount - 1) {
            capturedCount = activeTimelineIndex + 1
        }

        val slot: Int
        if (capturedCount < maxSnapshots) {
            slot = (headSlot + capturedCount) % maxSnapshots
            capturedCount++
            activeTimelineIndex = capturedCount - 1
        } else {
            slot = headSlot
            headSlot = (headSlot + 1) % maxSnapshots
            activeTimelineIndex = maxSnapshots - 1
        }

        world.exportSnapshot(snapshots[slot])
        snapshotTimesSec[slot] = simTimeSec
        metadataDelegate?.onCaptureSlot(slot)
        return activeTimelineIndex
    }

    fun onSimulationAdvanced(dtSec: Float, world: PhysicsWorld) {
        if (dtSec <= 0f) return
        simTimeSec += dtSec
        timeSinceCaptureSec += dtSec
        if (timeSinceCaptureSec >= snapshotIntervalSec) {
            timeSinceCaptureSec -= snapshotIntervalSec
            captureNow(world)
        }
    }

    fun scrubToIndex(timelineIndex: Int, world: PhysicsWorld): Boolean {
        if (capturedCount <= 0) return false
        val clamped = timelineIndex.coerceIn(0, capturedCount - 1)
        val slot = (headSlot + clamped) % maxSnapshots
        world.restoreSnapshot(snapshots[slot])
        metadataDelegate?.onRestoreSlot(slot)
        activeTimelineIndex = clamped
        simTimeSec = snapshotTimesSec[slot]
        timeSinceCaptureSec = 0f
        return true
    }

    fun getTimestampForIndex(timelineIndex: Int): Float {
        if (capturedCount <= 0) return 0f
        val clamped = timelineIndex.coerceIn(0, capturedCount - 1)
        val slot = (headSlot + clamped) % maxSnapshots
        return snapshotTimesSec[slot]
    }

    fun cyclePlaybackSpeed(): Float {
        playbackSpeed = when {
            playbackSpeed < 0.75f -> 1.0f
            playbackSpeed < 1.5f -> 2.0f
            else -> 0.5f
        }
        return playbackSpeed
    }

    fun recordInputEvent(
        eventType: Byte,
        x1: Float = 0f,
        y1: Float = 0f,
        x2: Float = 0f,
        y2: Float = 0f,
        paramValue: Float = 0f
    ) {
        inputEventLog.record(simTimeSec, eventType, x1, y1, x2, y2, paramValue)
    }

    companion object {
        const val DEFAULT_MAX_SNAPSHOTS = 15
        const val DEFAULT_SNAPSHOT_INTERVAL_SEC = 2.0f
    }
}
