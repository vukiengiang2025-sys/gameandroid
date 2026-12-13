package com.example.features.puzzle

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.ParticleData
import kotlin.math.ceil

/**
 * Rectangular target cup zone for Campaign Puzzle Mode (Phase 8A).
 * Evaluates collected active physical particles inside [goalX..goalX+goalWidth, goalY..goalY+goalHeight]
 * with zero heap allocations.
 */
class PuzzleGoalZone(
    var goalX: Float = 62f,
    var goalY: Float = 12f,
    var goalWidth: Float = 22f,
    var goalHeight: Float = 16f,
    var targetPercentage: Float = 0.80f,
    var holdDurationSeconds: Float = 2.0f,
    var invertedCup: Boolean = false
) {
    var collectedCount: Int = 0
        private set

    var requiredCount: Int = 1
        private set

    var collectedFraction: Float = 0f
        private set

    var holdElapsedSeconds: Float = 0f
        private set

    var isTargetMet: Boolean = false
        private set

    var isCompleted: Boolean = false
        private set

    fun configure(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        targetPct: Float = 0.80f,
        holdSeconds: Float = 2.0f,
        inverted: Boolean = false
    ) {
        goalX = x
        goalY = y
        goalWidth = width.coerceAtLeast(4f)
        goalHeight = height.coerceAtLeast(4f)
        targetPercentage = targetPct.coerceIn(0.05f, 1.0f)
        holdDurationSeconds = holdSeconds.coerceAtLeast(0.1f)
        invertedCup = inverted
        resetProgress()
    }

    fun resetProgress() {
        collectedCount = 0
        requiredCount = 1
        collectedFraction = 0f
        holdElapsedSeconds = 0f
        isTargetMet = false
        isCompleted = false
    }

    fun buildCupColliders(outColliders: ColliderBuffer) {
        val minX = goalX
        val maxX = goalX + goalWidth
        val minY = goalY
        val maxY = goalY + goalHeight

        // Left & right vertical cup walls
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_LINE,
            x1Val = minX, y1Val = minY,
            x2Val = minX, y2Val = maxY,
            radiusVal = 0.3f,
            priorityBoundary = true
        )
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_LINE,
            x1Val = maxX, y1Val = minY,
            x2Val = maxX, y2Val = maxY,
            radiusVal = 0.3f,
            priorityBoundary = true
        )
        // Closed base (bottom for standard gravity, top for inverted gravity)
        if (invertedCup) {
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = minX, y1Val = maxY,
                x2Val = maxX, y2Val = maxY,
                radiusVal = 0.3f,
                priorityBoundary = true
            )
        } else {
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = minX, y1Val = minY,
                x2Val = maxX, y2Val = minY,
                radiusVal = 0.3f,
                priorityBoundary = true
            )
        }
    }

    fun evaluate(data: ParticleData, referenceTotalParticles: Int, dt: Float) {
        val minX = goalX
        val maxX = goalX + goalWidth
        val minY = goalY
        val maxY = goalY + goalHeight

        val requiredFlags = ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val limit = data.highWaterCount

        var inside = 0
        for (i in 0 until limit) {
            if ((flags[i].toInt() and requiredFlags) != requiredFlags) continue
            val px = posX[i]
            val py = posY[i]
            if (px in minX..maxX && py in minY..maxY) {
                inside++
            }
        }

        val totalRef = referenceTotalParticles.coerceAtLeast(1)
        val req = ceil((totalRef * targetPercentage).toDouble()).toInt().coerceAtLeast(1)
        collectedCount = inside
        requiredCount = req
        collectedFraction = (inside.toFloat() / totalRef.toFloat()).coerceIn(0f, 1.5f)

        if (isCompleted) {
            isTargetMet = true
            holdElapsedSeconds = holdDurationSeconds
            return
        }

        if (inside >= req) {
            isTargetMet = true
            holdElapsedSeconds = (holdElapsedSeconds + dt).coerceAtMost(holdDurationSeconds)
            if (holdElapsedSeconds >= holdDurationSeconds) {
                isCompleted = true
            }
        } else {
            isTargetMet = false
            holdElapsedSeconds = (holdElapsedSeconds - dt * 1.5f).coerceAtLeast(0f)
        }
    }
}
