package com.example.core.audio

import com.example.core.physics.CollisionEventBuffer
import java.util.concurrent.atomic.AtomicLong

/**
 * Fixed-capacity, lock-free Single-Producer / Single-Consumer (SPSC) ring buffer
 * transferring collision impacts from the Physics/GL thread to the procedural audio thread
 * without locks or heap allocations.
 */
class LockFreeCollisionAudioQueue(
    val capacity: Int = DEFAULT_CAPACITY
) {
    init {
        require(capacity > 0) { "Queue capacity must be positive, got $capacity" }
    }

    private val impactSpeeds = FloatArray(capacity)
    private val impactPosX = FloatArray(capacity)
    private val colliderKinds = ByteArray(capacity)

    private val writeSeq = AtomicLong(0L)
    private val readSeq = AtomicLong(0L)

    @Volatile
    var droppedCount: Long = 0L
        private set

    val size: Int
        get() = (writeSeq.get() - readSeq.get()).toInt().coerceIn(0, capacity)

    fun push(speed: Float, posX: Float, colliderKind: Byte = KIND_PARTICLE): Boolean {
        val w = writeSeq.get()
        val r = readSeq.get()
        if (w - r >= capacity.toLong()) {
            droppedCount++
            return false
        }
        val slot = (w % capacity.toLong()).toInt()
        impactSpeeds[slot] = speed
        impactPosX[slot] = posX
        colliderKinds[slot] = colliderKind
        writeSeq.lazySet(w + 1L)
        return true
    }

    fun publishFrom(
        events: CollisionEventBuffer,
        particlePosX: FloatArray,
        minImpactSpeed: Float = 1.8f
    ): Int {
        val count = events.count
        var pushed = 0
        for (i in 0 until count) {
            val speed = events.impactSpeed[i]
            if (speed < minImpactSpeed) continue

            val pA = events.particleA[i]
            val x = if (pA in particlePosX.indices) particlePosX[pA] else 50f
            val kind = if (events.colliderIndex[i] >= 0) KIND_WALL else KIND_PARTICLE
            if (!push(speed, x, kind)) {
                break
            }
            pushed++
        }
        return pushed
    }

    fun drainInto(
        outSpeeds: FloatArray,
        outPosX: FloatArray,
        outKinds: ByteArray,
        maxItems: Int = outSpeeds.size
    ): Int {
        val w = writeSeq.get()
        val r = readSeq.get()
        val available = (w - r).toInt().coerceAtLeast(0)
        val toRead = minOf(available, maxItems, outSpeeds.size, outPosX.size, outKinds.size)
        if (toRead <= 0) return 0

        for (i in 0 until toRead) {
            val slot = ((r + i.toLong()) % capacity.toLong()).toInt()
            outSpeeds[i] = impactSpeeds[slot]
            outPosX[i] = impactPosX[slot]
            outKinds[i] = colliderKinds[slot]
        }
        readSeq.lazySet(r + toRead.toLong())
        return toRead
    }

    fun clear() {
        readSeq.set(writeSeq.get())
    }

    companion object {
        const val DEFAULT_CAPACITY = 2048
        const val KIND_PARTICLE: Byte = 0
        const val KIND_WALL: Byte = 1
    }
}
