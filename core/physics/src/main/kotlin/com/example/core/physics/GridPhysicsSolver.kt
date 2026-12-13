package com.example.core.physics

import kotlin.math.sqrt

/**
 * Primary Phase 2 physics solver implementing IPhysicsSolver with:
 * - SpatialGrid (uniform 3x3 neighbor hashing)
 * - DensityPressureField (pressure gradient repulsion above densityThreshold)
 * - Semi-Implicit Euler velocity & position integration
 * - CollisionSolver (budgeted particle-particle collisions + 100% priority boundary colliders)
 * - Smooth 60Hz sub-frame render state interpolation
 *
 * Strictly zero heap allocations inside step() and interpolateRenderState().
 */
class GridPhysicsSolver : IPhysicsSolver {

    private var dataRef: ParticleData? = null
    private var worldWidth: Float = PhysicsWorld.DEFAULT_WORLD_WIDTH
    private var worldHeight: Float = PhysicsWorld.DEFAULT_WORLD_HEIGHT

    private lateinit var spatialGrid: SpatialGrid
    private lateinit var pressureField: DensityPressureField
    private val collisionSolver = CollisionSolver()
    private val snapshotDelegate = PhysicsWorld.SkeletonPhysicsSolver()

    // Preallocated start-of-substep positions for smooth interpolation and tunnel-proof priority walls.
    private var preStepPosX: FloatArray = FloatArray(0)
    private var preStepPosY: FloatArray = FloatArray(0)
    private var lastSteppedLimit: Int = 0
    private var stepCounter: Long = 0L

    var lastPeakDensity: Float = 0f
        private set

    var emitLowSpeedCollisionEvents: Boolean
        get() = collisionSolver.emitLowSpeedEvents
        set(value) {
            collisionSolver.emitLowSpeedEvents = value
        }

    override fun init(data: ParticleData, worldWidth: Float, worldHeight: Float) {
        this.dataRef = data
        this.worldWidth = worldWidth
        this.worldHeight = worldHeight
        this.lastSteppedLimit = 0
        this.stepCounter = 0L
        this.lastPeakDensity = 0f

        spatialGrid = SpatialGrid(
            gridWidth = data.gridWidth,
            gridHeight = data.gridHeight,
            worldWidth = worldWidth,
            worldHeight = worldHeight
        )
        pressureField = DensityPressureField(
            gridWidth = data.gridWidth,
            gridHeight = data.gridHeight
        )
        if (preStepPosX.size != data.maxParticles) {
            preStepPosX = FloatArray(data.maxParticles)
            preStepPosY = FloatArray(data.maxParticles)
        }
        snapshotDelegate.init(data, worldWidth, worldHeight)
    }

    override fun step(
        frameDeltaTime: Float,
        params: SimulationParams,
        colliders: ColliderBuffer,
        outEvents: CollisionEventBuffer
    ): PhysicsMetrics {
        val data = dataRef ?: return PhysicsMetrics()
        val startNs = System.nanoTime()

        val dt = frameDeltaTime
        val gx = params.gravityX
        val gy = params.gravityY
        val limit = data.highWaterCount
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val sleepingBit = ParticleData.FLAG_SLEEPING.toInt()

        val posX = data.posX
        val posY = data.posY
        val velX = data.velX
        val velY = data.velY
        val flags = data.flags
        val types = data.particleType
        val prevX = data.prevPosX
        val prevY = data.prevPosY

        // 1. Capture start-of-substep positions for priority wall side detection & render interpolation
        lastSteppedLimit = limit
        if (limit > 0) {
            System.arraycopy(posX, 0, preStepPosX, 0, limit)
            System.arraycopy(posY, 0, preStepPosY, 0, limit)
            if (prevX != null && prevY != null) {
                System.arraycopy(posX, 0, prevX, 0, limit)
                System.arraycopy(posY, 0, prevY, 0, limit)
            }
        }

        // 2. Build grid and apply density pressure gradient forces when over densityThreshold
        spatialGrid.build(data)
        pressureField.applyPressureForces(
            data = data,
            grid = spatialGrid,
            densityThreshold = params.densityThreshold,
            dt = dt
        )
        lastPeakDensity = pressureField.peakDensity

        // 3. Semi-Implicit Euler integration (gravity + velocity clamp + position update)
        val maxSpeedSqLimit = MAX_PARTICLE_SPEED * MAX_PARTICLE_SPEED
        for (i in 0 until limit) {
            val f = flags[i].toInt()
            if ((f and activeBit) == 0 || (f and sleepingBit) != 0) continue

            val invMass = data.getTypeInvMass(types[i].toInt() and 0xFF)
            var vx = velX[i]
            var vy = velY[i]
            if (invMass > 0f) {
                vx += gx * dt
                vy += gy * dt
            }

            val spdSq = vx * vx + vy * vy
            if (spdSq > maxSpeedSqLimit) {
                val scale = MAX_PARTICLE_SPEED / sqrt(spdSq)
                vx *= scale
                vy *= scale
            }

            velX[i] = vx
            velY[i] = vy
            posX[i] += vx * dt
            posY[i] += vy * dt
        }

        // 4. Rebuild spatial grid after advection and resolve particle-particle & collider constraints
        spatialGrid.build(data)
        collisionSolver.resolveParticleCollisions(
            data = data,
            grid = spatialGrid,
            collisionBudgetPerStep = params.collisionBudgetPerStep,
            outEvents = outEvents,
            stepCounter = stepCounter++
        )
        collisionSolver.resolveNonPriorityColliders(
            data = data,
            colliders = colliders,
            prePosX = preStepPosX,
            prePosY = preStepPosY,
            outEvents = outEvents
        )
        collisionSolver.resolvePriorityBoundariesAndWorldBounds(
            data = data,
            colliders = colliders,
            prePosX = preStepPosX,
            prePosY = preStepPosY,
            worldWidth = worldWidth,
            worldHeight = worldHeight,
            outEvents = outEvents
        )

        // 5. Measure maxSpeed across active particles
        var maxSpeedSq = 0f
        for (i in 0 until limit) {
            if ((flags[i].toInt() and activeBit) == 0) continue
            val spdSq = velX[i] * velX[i] + velY[i] * velY[i]
            if (spdSq > maxSpeedSq) maxSpeedSq = spdSq
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000f
        return PhysicsMetrics(
            physicsStepMs = elapsedMs,
            substepsExecuted = 1,
            droppedSimulationTime = 0f,
            isSimulationSlowdown = false,
            maxOverlap = collisionSolver.lastMaxOverlap,
            avgOverlap = collisionSolver.lastAvgOverlap,
            maxSpeed = sqrt(maxSpeedSq),
            boundaryPenetration = collisionSolver.lastBoundaryPenetration
        )
    }

    override fun interpolateRenderState(alpha: Float, data: ParticleData) {
        val posX = data.posX
        val posY = data.posY
        val renderX = data.renderPosX
        val renderY = data.renderPosY
        val flags = data.flags
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val limit = data.highWaterCount
        val clampedAlpha = alpha.coerceIn(0f, 1f)
        val invAlpha = 1f - clampedAlpha

        if (preStepPosX.size >= limit && stepCounter > 0L) {
            for (i in 0 until limit) {
                if ((flags[i].toInt() and activeBit) != 0) {
                    val px = posX[i]
                    val py = posY[i]
                    if (i < lastSteppedLimit) {
                        val preX = preStepPosX[i]
                        val preY = preStepPosY[i]
                        val dx = px - preX
                        val dy = py - preY
                        if (dx * dx + dy * dy <= 16f) {
                            renderX[i] = invAlpha * preX + clampedAlpha * px
                            renderY[i] = invAlpha * preY + clampedAlpha * py
                        } else {
                            renderX[i] = px
                            renderY[i] = py
                        }
                    } else {
                        renderX[i] = px
                        renderY[i] = py
                    }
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
        val copyCount = outData.highWaterCount
        if (copyCount > 0 && preStepPosX.size >= copyCount) {
            System.arraycopy(outData.posX, 0, preStepPosX, 0, copyCount)
            System.arraycopy(outData.posY, 0, preStepPosY, 0, copyCount)
        }
        stepCounter = 0L
    }

    companion object {
        private const val MAX_PARTICLE_SPEED = 240f
    }
}
