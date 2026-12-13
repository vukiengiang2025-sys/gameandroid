package com.example.core.physics

import kotlin.math.abs

/**
 * Single Source of Truth for simulation state ownership.
 * Owns ParticleData and ColliderBuffer exclusively and coordinates Fixed Timestep execution.
 */
class PhysicsWorld(
    maxParticles: Int = ParticleData.DEFAULT_MAX_PARTICLES,
    typeCount: Int = ParticleData.DEFAULT_TYPE_COUNT,
    gridWidth: Int = ParticleData.DEFAULT_GRID_WIDTH,
    gridHeight: Int = ParticleData.DEFAULT_GRID_HEIGHT,
    maxColliders: Int = ColliderBuffer.DEFAULT_CAPACITY,
    maxCollisionEvents: Int = CollisionEventBuffer.DEFAULT_CAPACITY,
    enableSweptCollision: Boolean = false,
    enableSpawnGeneration: Boolean = false,
    enableLife: Boolean = false,
    val worldWidth: Float = DEFAULT_WORLD_WIDTH,
    val worldHeight: Float = DEFAULT_WORLD_HEIGHT,
    private val solver: IPhysicsSolver = GridPhysicsSolver()
) {
    val particleData: ParticleData = ParticleData(
        maxParticles = maxParticles,
        typeCount = typeCount,
        gridWidth = gridWidth,
        gridHeight = gridHeight,
        enableSweptCollision = enableSweptCollision,
        enableSpawnGeneration = enableSpawnGeneration,
        enableLife = enableLife
    )

    val colliders: ColliderBuffer = ColliderBuffer(capacity = maxColliders)
    val collisionEvents: CollisionEventBuffer = CollisionEventBuffer(capacity = maxCollisionEvents)

    // Preallocated lightweight view pointing directly to ParticleData arrays (zero-copy).
    private val renderSnapshot: RenderSnapshot = RenderSnapshot(
        renderPosX = particleData.renderPosX,
        renderPosY = particleData.renderPosY,
        radius = particleData.radius,
        colorPacked = particleData.colorPacked,
        flags = particleData.flags,
        activeCount = particleData.activeCount
    )

    private var accumulator: Float = 0f
    var totalSubstepsExecuted: Long = 0L
        private set
    var totalDroppedSimulationTime: Double = 0.0
        private set

    init {
        require(worldWidth > 0f) { "worldWidth must be positive, got $worldWidth" }
        require(worldHeight > 0f) { "worldHeight must be positive, got $worldHeight" }
        solver.init(particleData, worldWidth, worldHeight)
    }

    /**
     * Executes Fixed Timestep 120Hz simulation loop per ADR-003.
     * Never silently increases fixedDt; caps substeps per frame and reports droppedSimulationTime.
     */
    fun stepFrame(
        frameDeltaTime: Float,
        params: SimulationParams = SimulationParams(),
        onPreSubstep: ((PhysicsWorld, Float) -> Unit)? = null,
        onPostSubstep: ((PhysicsWorld, CollisionEventBuffer) -> Unit)? = null
    ): PhysicsMetrics {
        require(abs(params.fixedDt - FIXED_DT) <= DT_EPSILON) {
            "SimulationParams.fixedDt must remain fixed at 1/120f ($FIXED_DT), got ${params.fixedDt}"
        }

        val stepStartNs = System.nanoTime()
        val sanitizedDt = if (frameDeltaTime.isNaN() || frameDeltaTime <= 0f) 0f else frameDeltaTime
        accumulator += sanitizedDt

        var droppedSimulationTime = 0f
        if (accumulator > params.maxAccumulator) {
            droppedSimulationTime += (accumulator - params.maxAccumulator)
            accumulator = params.maxAccumulator
        }

        var substepsExecuted = 0
        var maxOverlap = 0f
        var avgOverlap = 0f
        var maxSpeed = 0f
        var boundaryPenetration = 0f

        collisionEvents.clear()

        while (accumulator + DT_EPSILON >= FIXED_DT && substepsExecuted < params.maxSubstepsPerFrame) {
            onPreSubstep?.invoke(this, FIXED_DT)
            val substepMetrics = solver.step(FIXED_DT, params, colliders, collisionEvents)
            onPostSubstep?.invoke(this, collisionEvents)

            if (substepMetrics.maxOverlap > maxOverlap) maxOverlap = substepMetrics.maxOverlap
            avgOverlap += substepMetrics.avgOverlap
            if (substepMetrics.maxSpeed > maxSpeed) maxSpeed = substepMetrics.maxSpeed
            if (substepMetrics.boundaryPenetration > boundaryPenetration) {
                boundaryPenetration = substepMetrics.boundaryPenetration
            }

            accumulator = (accumulator - FIXED_DT).coerceAtLeast(0f)
            substepsExecuted++
            totalSubstepsExecuted++
        }

        if (substepsExecuted > 0) {
            avgOverlap /= substepsExecuted.toFloat()
        }

        if (accumulator + DT_EPSILON >= FIXED_DT) {
            val excessSteps = ((accumulator + DT_EPSILON) / FIXED_DT).toInt()
            if (excessSteps > 0) {
                val droppedFromSubstepCap = excessSteps * FIXED_DT
                accumulator = (accumulator - droppedFromSubstepCap).coerceAtLeast(0f)
                droppedSimulationTime += droppedFromSubstepCap
            }
        }

        totalDroppedSimulationTime += droppedSimulationTime.toDouble()

        val alpha = (accumulator / FIXED_DT).coerceIn(0f, 1f)
        solver.interpolateRenderState(alpha, particleData)
        renderSnapshot.activeCount = particleData.activeCount

        val physicsStepMs = (System.nanoTime() - stepStartNs) / 1_000_000f

        return PhysicsMetrics(
            physicsStepMs = physicsStepMs,
            substepsExecuted = substepsExecuted,
            droppedSimulationTime = droppedSimulationTime,
            isSimulationSlowdown = droppedSimulationTime > 0f,
            maxOverlap = maxOverlap,
            avgOverlap = avgOverlap,
            maxSpeed = maxSpeed,
            boundaryPenetration = boundaryPenetration
        )
    }

    /**
     * Returns the single reusable zero-copy RenderSnapshot view backed by owned ParticleData arrays.
     */
    fun getRenderSnapshot(): RenderSnapshot {
        renderSnapshot.activeCount = particleData.activeCount
        return renderSnapshot
    }

    fun exportSnapshot(outSnapshot: StateSnapshot) {
        solver.exportSnapshot(particleData, colliders, outSnapshot)
    }

    fun restoreSnapshot(inSnapshot: StateSnapshot) {
        solver.restoreSnapshot(inSnapshot, particleData, colliders)
        accumulator = 0f
        renderSnapshot.activeCount = particleData.activeCount
    }

    fun reset() {
        particleData.clear()
        colliders.clear()
        collisionEvents.clear()
        accumulator = 0f
        totalSubstepsExecuted = 0L
        totalDroppedSimulationTime = 0.0
        renderSnapshot.activeCount = 0
        solver.init(particleData, worldWidth, worldHeight)
    }

    /**
     * Phase 0A minimal solver stub fulfilling IPhysicsSolver lifecycle and snapshot contracts
     * without introducing collision algorithms reserved for Phase 2.
     */
    class SkeletonPhysicsSolver : IPhysicsSolver {
        private var dataRef: ParticleData? = null
        private var width: Float = 0f
        private var height: Float = 0f

        override fun init(data: ParticleData, worldWidth: Float, worldHeight: Float) {
            dataRef = data
            width = worldWidth
            height = worldHeight
        }

        override fun step(
            frameDeltaTime: Float,
            params: SimulationParams,
            colliders: ColliderBuffer,
            outEvents: CollisionEventBuffer
        ): PhysicsMetrics {
            val startNs = System.nanoTime()
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000f
            return PhysicsMetrics(
                physicsStepMs = elapsedMs,
                substepsExecuted = 1,
                droppedSimulationTime = 0f,
                isSimulationSlowdown = false
            )
        }

        override fun interpolateRenderState(alpha: Float, data: ParticleData) {
            val count = data.highWaterCount
            for (i in 0 until count) {
                if ((data.flags[i].toInt() and ParticleData.FLAG_ACTIVE.toInt()) != 0) {
                    data.renderPosX[i] = data.posX[i]
                    data.renderPosY[i] = data.posY[i]
                }
            }
        }

        override fun exportSnapshot(
            data: ParticleData,
            colliders: ColliderBuffer,
            outSnapshot: StateSnapshot
        ) {
            require(outSnapshot.maxParticles >= data.maxParticles) {
                "StateSnapshot capacity (${outSnapshot.maxParticles}) < ParticleData capacity (${data.maxParticles})"
            }
            require(outSnapshot.typeCount >= data.typeCount) {
                "StateSnapshot typeCount (${outSnapshot.typeCount}) < ParticleData typeCount (${data.typeCount})"
            }
            require(outSnapshot.maxColliders >= colliders.capacity) {
                "StateSnapshot maxColliders (${outSnapshot.maxColliders}) < ColliderBuffer capacity (${colliders.capacity})"
            }

            outSnapshot.timestamp = System.nanoTime()
            outSnapshot.activeCount = data.activeCount
            outSnapshot.highWaterCount = data.highWaterCount
            outSnapshot.freeCount = data.freeCount

            val copyCount = data.highWaterCount
            if (copyCount > 0) {
                System.arraycopy(data.posX, 0, outSnapshot.posX, 0, copyCount)
                System.arraycopy(data.posY, 0, outSnapshot.posY, 0, copyCount)
                System.arraycopy(data.renderPosX, 0, outSnapshot.renderPosX, 0, copyCount)
                System.arraycopy(data.renderPosY, 0, outSnapshot.renderPosY, 0, copyCount)
                System.arraycopy(data.velX, 0, outSnapshot.velX, 0, copyCount)
                System.arraycopy(data.velY, 0, outSnapshot.velY, 0, copyCount)
                System.arraycopy(data.radius, 0, outSnapshot.radius, 0, copyCount)
                System.arraycopy(data.colorPacked, 0, outSnapshot.colorPacked, 0, copyCount)
                System.arraycopy(data.particleType, 0, outSnapshot.particleType, 0, copyCount)
                System.arraycopy(data.flags, 0, outSnapshot.flags, 0, copyCount)
            }
            if (data.freeCount > 0) {
                System.arraycopy(data.freeIndices, 0, outSnapshot.freeIndices, 0, data.freeCount)
            }

            System.arraycopy(data.typeInvMass, 0, outSnapshot.typeInvMass, 0, data.typeCount)
            System.arraycopy(data.typeRestitution, 0, outSnapshot.typeRestitution, 0, data.typeCount)
            System.arraycopy(data.typeFriction, 0, outSnapshot.typeFriction, 0, data.typeCount)
            System.arraycopy(data.typeCollisionMask, 0, outSnapshot.typeCollisionMask, 0, data.typeCount)

            val srcPrevX = data.prevPosX
            val srcPrevY = data.prevPosY
            if (srcPrevX != null && srcPrevY != null) {
                outSnapshot.hasSweptCollision = true
                val dstPrevX = outSnapshot.prevPosX ?: FloatArray(outSnapshot.maxParticles).also {
                    outSnapshot.prevPosX = it
                }
                val dstPrevY = outSnapshot.prevPosY ?: FloatArray(outSnapshot.maxParticles).also {
                    outSnapshot.prevPosY = it
                }
                if (copyCount > 0) {
                    System.arraycopy(srcPrevX, 0, dstPrevX, 0, copyCount)
                    System.arraycopy(srcPrevY, 0, dstPrevY, 0, copyCount)
                }
            } else {
                outSnapshot.hasSweptCollision = false
            }

            val srcGen = data.spawnGeneration
            if (srcGen != null) {
                outSnapshot.hasSpawnGeneration = true
                val dstGen = outSnapshot.spawnGeneration ?: ShortArray(outSnapshot.maxParticles).also {
                    outSnapshot.spawnGeneration = it
                }
                if (copyCount > 0) {
                    System.arraycopy(srcGen, 0, dstGen, 0, copyCount)
                }
            } else {
                outSnapshot.hasSpawnGeneration = false
            }

            val srcLife = data.life
            if (srcLife != null) {
                outSnapshot.hasLife = true
                val dstLife = outSnapshot.life ?: FloatArray(outSnapshot.maxParticles).also {
                    outSnapshot.life = it
                }
                if (copyCount > 0) {
                    System.arraycopy(srcLife, 0, dstLife, 0, copyCount)
                }
            } else {
                outSnapshot.hasLife = false
            }

            outSnapshot.colliderCount = colliders.count
            if (colliders.count > 0) {
                System.arraycopy(colliders.type, 0, outSnapshot.colliderType, 0, colliders.count)
                System.arraycopy(colliders.x1, 0, outSnapshot.colliderX1, 0, colliders.count)
                System.arraycopy(colliders.y1, 0, outSnapshot.colliderY1, 0, colliders.count)
                System.arraycopy(colliders.x2, 0, outSnapshot.colliderX2, 0, colliders.count)
                System.arraycopy(colliders.y2, 0, outSnapshot.colliderY2, 0, colliders.count)
                System.arraycopy(colliders.radius, 0, outSnapshot.colliderRadius, 0, colliders.count)
                System.arraycopy(colliders.angle, 0, outSnapshot.colliderAngle, 0, colliders.count)
                System.arraycopy(
                    colliders.isPriorityBoundary,
                    0,
                    outSnapshot.colliderIsPriorityBoundary,
                    0,
                    colliders.count
                )
            }
        }

        override fun restoreSnapshot(
            inSnapshot: StateSnapshot,
            outData: ParticleData,
            outColliders: ColliderBuffer
        ) {
            require(outData.maxParticles >= inSnapshot.highWaterCount) {
                "ParticleData capacity (${outData.maxParticles}) < snapshot highWaterCount (${inSnapshot.highWaterCount})"
            }
            require(outColliders.capacity >= inSnapshot.colliderCount) {
                "ColliderBuffer capacity (${outColliders.capacity}) < snapshot colliderCount (${inSnapshot.colliderCount})"
            }

            outData.clear()
            outData.activeCount = inSnapshot.activeCount
            outData.highWaterCount = inSnapshot.highWaterCount
            outData.freeCount = inSnapshot.freeCount

            val copyCount = inSnapshot.highWaterCount
            if (copyCount > 0) {
                System.arraycopy(inSnapshot.posX, 0, outData.posX, 0, copyCount)
                System.arraycopy(inSnapshot.posY, 0, outData.posY, 0, copyCount)
                System.arraycopy(inSnapshot.renderPosX, 0, outData.renderPosX, 0, copyCount)
                System.arraycopy(inSnapshot.renderPosY, 0, outData.renderPosY, 0, copyCount)
                System.arraycopy(inSnapshot.velX, 0, outData.velX, 0, copyCount)
                System.arraycopy(inSnapshot.velY, 0, outData.velY, 0, copyCount)
                System.arraycopy(inSnapshot.radius, 0, outData.radius, 0, copyCount)
                System.arraycopy(inSnapshot.colorPacked, 0, outData.colorPacked, 0, copyCount)
                System.arraycopy(inSnapshot.particleType, 0, outData.particleType, 0, copyCount)
                System.arraycopy(inSnapshot.flags, 0, outData.flags, 0, copyCount)
            }
            if (inSnapshot.freeCount > 0) {
                System.arraycopy(inSnapshot.freeIndices, 0, outData.freeIndices, 0, inSnapshot.freeCount)
            }

            val typeCopyCount = minOf(outData.typeCount, inSnapshot.typeCount)
            System.arraycopy(inSnapshot.typeInvMass, 0, outData.typeInvMass, 0, typeCopyCount)
            System.arraycopy(inSnapshot.typeRestitution, 0, outData.typeRestitution, 0, typeCopyCount)
            System.arraycopy(inSnapshot.typeFriction, 0, outData.typeFriction, 0, typeCopyCount)
            System.arraycopy(inSnapshot.typeCollisionMask, 0, outData.typeCollisionMask, 0, typeCopyCount)

            if (inSnapshot.hasSweptCollision) {
                outData.enableSweptCollisionExtension()
                val dstPrevX = outData.prevPosX
                val dstPrevY = outData.prevPosY
                val srcPrevX = inSnapshot.prevPosX
                val srcPrevY = inSnapshot.prevPosY
                if (dstPrevX != null && dstPrevY != null && srcPrevX != null && srcPrevY != null && copyCount > 0) {
                    System.arraycopy(srcPrevX, 0, dstPrevX, 0, copyCount)
                    System.arraycopy(srcPrevY, 0, dstPrevY, 0, copyCount)
                }
            }

            if (inSnapshot.hasSpawnGeneration) {
                outData.enableSpawnGenerationExtension()
                val dstGen = outData.spawnGeneration
                val srcGen = inSnapshot.spawnGeneration
                if (dstGen != null && srcGen != null && copyCount > 0) {
                    System.arraycopy(srcGen, 0, dstGen, 0, copyCount)
                }
            }

            if (inSnapshot.hasLife) {
                outData.enableLifeExtension()
                val dstLife = outData.life
                val srcLife = inSnapshot.life
                if (dstLife != null && srcLife != null && copyCount > 0) {
                    System.arraycopy(srcLife, 0, dstLife, 0, copyCount)
                }
            }

            outColliders.count = inSnapshot.colliderCount
            if (inSnapshot.colliderCount > 0) {
                System.arraycopy(inSnapshot.colliderType, 0, outColliders.type, 0, inSnapshot.colliderCount)
                System.arraycopy(inSnapshot.colliderX1, 0, outColliders.x1, 0, inSnapshot.colliderCount)
                System.arraycopy(inSnapshot.colliderY1, 0, outColliders.y1, 0, inSnapshot.colliderCount)
                System.arraycopy(inSnapshot.colliderX2, 0, outColliders.x2, 0, inSnapshot.colliderCount)
                System.arraycopy(inSnapshot.colliderY2, 0, outColliders.y2, 0, inSnapshot.colliderCount)
                System.arraycopy(inSnapshot.colliderRadius, 0, outColliders.radius, 0, inSnapshot.colliderCount)
                System.arraycopy(inSnapshot.colliderAngle, 0, outColliders.angle, 0, inSnapshot.colliderCount)
                System.arraycopy(
                    inSnapshot.colliderIsPriorityBoundary,
                    0,
                    outColliders.isPriorityBoundary,
                    0,
                    inSnapshot.colliderCount
                )
            }
        }
    }

    companion object {
        const val FIXED_DT: Float = 1f / 120f
        const val DEFAULT_WORLD_WIDTH: Float = 100f
        const val DEFAULT_WORLD_HEIGHT: Float = 100f
        private const val DT_EPSILON: Float = 1e-6f
    }
}
