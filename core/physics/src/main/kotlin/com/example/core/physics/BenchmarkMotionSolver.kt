package com.example.core.physics

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Phase 1 benchmark solver implementing IPhysicsSolver with simple Euler velocity integration,
 * gravity, and rectangular boundary reflection.
 * Intentionally excludes Spatial Grid and particle-particle collisions (reserved for Phase 2).
 */
class BenchmarkMotionSolver : IPhysicsSolver {

    private var particleData: ParticleData? = null
    private var worldWidth: Float = PhysicsWorld.DEFAULT_WORLD_WIDTH
    private var worldHeight: Float = PhysicsWorld.DEFAULT_WORLD_HEIGHT
    private val snapshotDelegate = PhysicsWorld.SkeletonPhysicsSolver()

    override fun init(data: ParticleData, worldWidth: Float, worldHeight: Float) {
        this.particleData = data
        this.worldWidth = worldWidth
        this.worldHeight = worldHeight
        snapshotDelegate.init(data, worldWidth, worldHeight)
    }

    override fun step(
        frameDeltaTime: Float,
        params: SimulationParams,
        colliders: ColliderBuffer,
        outEvents: CollisionEventBuffer
    ): PhysicsMetrics {
        val data = particleData ?: return PhysicsMetrics()
        val startNs = System.nanoTime()

        val dt = frameDeltaTime
        val gx = params.gravityX
        val gy = params.gravityY
        val w = worldWidth
        val h = worldHeight

        val posX = data.posX
        val posY = data.posY
        val velX = data.velX
        val velY = data.velY
        val radius = data.radius
        val flags = data.flags
        val types = data.particleType
        val prevX = data.prevPosX
        val prevY = data.prevPosY
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val sleepingBit = ParticleData.FLAG_SLEEPING.toInt()

        var maxSpeedSq = 0f
        var maxBoundaryPenetration = 0f

        val limit = data.highWaterCount
        for (i in 0 until limit) {
            val f = flags[i].toInt()
            if ((f and activeBit) == 0 || (f and sleepingBit) != 0) continue

            var px = posX[i]
            var py = posY[i]
            if (prevX != null && prevY != null) {
                prevX[i] = px
                prevY[i] = py
            }

            var vx = velX[i] + gx * dt
            var vy = velY[i] + gy * dt
            px += vx * dt
            py += vy * dt

            val r = radius[i]
            val minX = r
            val maxX = w - r
            val minY = r
            val maxY = h - r
            val restitution = data.getTypeRestitution(types[i].toInt() and 0xFF)

            if (px < minX) {
                val pen = minX - px
                if (pen > maxBoundaryPenetration) maxBoundaryPenetration = pen
                px = minX
                if (vx < 0f) vx = -vx * restitution
            } else if (px > maxX) {
                val pen = px - maxX
                if (pen > maxBoundaryPenetration) maxBoundaryPenetration = pen
                px = maxX
                if (vx > 0f) vx = -vx * restitution
            }

            if (py < minY) {
                val pen = minY - py
                if (pen > maxBoundaryPenetration) maxBoundaryPenetration = pen
                py = minY
                if (vy < 0f) vy = -vy * restitution
            } else if (py > maxY) {
                val pen = py - maxY
                if (pen > maxBoundaryPenetration) maxBoundaryPenetration = pen
                py = maxY
                if (vy > 0f) vy = -vy * restitution
            }

            posX[i] = px
            posY[i] = py
            velX[i] = vx
            velY[i] = vy

            val speedSq = vx * vx + vy * vy
            if (speedSq > maxSpeedSq) {
                maxSpeedSq = speedSq
            }
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000f
        return PhysicsMetrics(
            physicsStepMs = elapsedMs,
            substepsExecuted = 1,
            droppedSimulationTime = 0f,
            isSimulationSlowdown = false,
            maxOverlap = 0f,
            avgOverlap = 0f,
            maxSpeed = sqrt(max(0f, maxSpeedSq)),
            boundaryPenetration = maxBoundaryPenetration
        )
    }

    override fun interpolateRenderState(alpha: Float, data: ParticleData) {
        val posX = data.posX
        val posY = data.posY
        val renderX = data.renderPosX
        val renderY = data.renderPosY
        val flags = data.flags
        val prevX = data.prevPosX
        val prevY = data.prevPosY
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val limit = data.highWaterCount

        if (prevX != null && prevY != null) {
            val invAlpha = 1f - alpha
            for (i in 0 until limit) {
                if ((flags[i].toInt() and activeBit) != 0) {
                    renderX[i] = invAlpha * prevX[i] + alpha * posX[i]
                    renderY[i] = invAlpha * prevY[i] + alpha * posY[i]
                }
            }
        } else {
            for (i in 0 until limit) {
                if ((flags[i].toInt() and activeBit) != 0) {
                    renderX[i] = posX[i]
                    renderY[i] = posY[i]
                }
            }
        }
    }

    override fun exportSnapshot(
        data: ParticleData,
        colliders: ColliderBuffer,
        outSnapshot: StateSnapshot
    ) {
        snapshotDelegate.exportSnapshot(data, colliders, outSnapshot)
    }

    override fun restoreSnapshot(
        inSnapshot: StateSnapshot,
        outData: ParticleData,
        outColliders: ColliderBuffer
    ) {
        snapshotDelegate.restoreSnapshot(inSnapshot, outData, outColliders)
    }
}
