package com.example.core.physics

enum class QualityTier {
    LOW,
    MEDIUM,
    HIGH
}

data class SimulationParams(
    val gravityX: Float = 0f,
    val gravityY: Float = -9.81f,
    val fixedDt: Float = 1f / 120f,
    val maxSubstepsPerFrame: Int = 3,
    val maxAccumulator: Float = 0.05f,
    val collisionBudgetPerStep: Int = 200_000,
    val densityThreshold: Float = 0.85f
) {
    init {
        require(fixedDt > 0f) { "fixedDt must be positive, got $fixedDt" }
        require(maxSubstepsPerFrame > 0) { "maxSubstepsPerFrame must be positive, got $maxSubstepsPerFrame" }
        require(maxAccumulator >= fixedDt) { "maxAccumulator ($maxAccumulator) must be >= fixedDt ($fixedDt)" }
    }
}

class ColliderBuffer(val capacity: Int = DEFAULT_CAPACITY) {
    init {
        require(capacity > 0) { "ColliderBuffer capacity must be positive, got $capacity" }
    }

    val type: ByteArray = ByteArray(capacity)
    val x1: FloatArray = FloatArray(capacity)
    val y1: FloatArray = FloatArray(capacity)
    val x2: FloatArray = FloatArray(capacity)
    val y2: FloatArray = FloatArray(capacity)
    val radius: FloatArray = FloatArray(capacity)
    val angle: FloatArray = FloatArray(capacity)
    val isPriorityBoundary: BooleanArray = BooleanArray(capacity)
    var count: Int = 0
        internal set

    fun clear() {
        count = 0
    }

    fun addCollider(
        colliderType: Byte,
        x1Val: Float,
        y1Val: Float,
        x2Val: Float = 0f,
        y2Val: Float = 0f,
        radiusVal: Float = 0f,
        angleVal: Float = 0f,
        priorityBoundary: Boolean = false
    ): Int {
        if (count >= capacity) return -1
        val index = count++
        type[index] = colliderType
        x1[index] = x1Val
        y1[index] = y1Val
        x2[index] = x2Val
        y2[index] = y2Val
        radius[index] = radiusVal
        angle[index] = angleVal
        isPriorityBoundary[index] = priorityBoundary
        return index
    }

    companion object {
        const val DEFAULT_CAPACITY = 256
        const val TYPE_LINE: Byte = 0
        const val TYPE_CIRCLE: Byte = 1
        const val TYPE_ARC: Byte = 2
        const val TYPE_BOX: Byte = 3
    }
}

class CollisionEventBuffer(val capacity: Int = DEFAULT_CAPACITY) {
    init {
        require(capacity > 0) { "CollisionEventBuffer capacity must be positive, got $capacity" }
    }

    val particleA: IntArray = IntArray(capacity)
    val particleB: IntArray = IntArray(capacity)
    val colliderIndex: IntArray = IntArray(capacity)
    val impactSpeed: FloatArray = FloatArray(capacity)
    var count: Int = 0
        internal set
    var overflowCount: Int = 0
        private set

    fun clear() {
        count = 0
        overflowCount = 0
    }

    fun record(
        particleAIndex: Int,
        particleBIndex: Int,
        colliderIdx: Int,
        speed: Float
    ): Boolean {
        if (count >= capacity) {
            overflowCount++
            return false
        }
        val idx = count++
        particleA[idx] = particleAIndex
        particleB[idx] = particleBIndex
        colliderIndex[idx] = colliderIdx
        impactSpeed[idx] = speed
        return true
    }

    companion object {
        const val DEFAULT_CAPACITY = 4096
    }
}

class StateSnapshot(
    val maxParticles: Int,
    val typeCount: Int,
    val maxColliders: Int
) {
    init {
        require(maxParticles > 0) { "maxParticles must be positive" }
        require(typeCount in 1..ParticleData.MAX_TYPES) { "typeCount must be in 1..${ParticleData.MAX_TYPES}" }
        require(maxColliders > 0) { "maxColliders must be positive" }
    }

    var timestamp: Long = 0L
    var activeCount: Int = 0
    var highWaterCount: Int = 0
    var freeCount: Int = 0

    // Particle core state copy buffers
    val freeIndices: IntArray = IntArray(maxParticles)
    val posX: FloatArray = FloatArray(maxParticles)
    val posY: FloatArray = FloatArray(maxParticles)
    val renderPosX: FloatArray = FloatArray(maxParticles)
    val renderPosY: FloatArray = FloatArray(maxParticles)
    val velX: FloatArray = FloatArray(maxParticles)
    val velY: FloatArray = FloatArray(maxParticles)
    val radius: FloatArray = FloatArray(maxParticles)
    val colorPacked: IntArray = IntArray(maxParticles)
    val particleType: ByteArray = ByteArray(maxParticles)
    val flags: ByteArray = ByteArray(maxParticles)

    // Particle type table copy buffers
    val typeInvMass: FloatArray = FloatArray(typeCount)
    val typeRestitution: FloatArray = FloatArray(typeCount)
    val typeFriction: FloatArray = FloatArray(typeCount)
    val typeCollisionMask: IntArray = IntArray(typeCount)

    // Optional Tier 2 extension state copy flags & lazy buffers
    var hasSweptCollision: Boolean = false
    var prevPosX: FloatArray? = null
    var prevPosY: FloatArray? = null

    var hasSpawnGeneration: Boolean = false
    var spawnGeneration: ShortArray? = null

    var hasLife: Boolean = false
    var life: FloatArray? = null

    // Collider buffer copy
    var colliderCount: Int = 0
    val colliderType: ByteArray = ByteArray(maxColliders)
    val colliderX1: FloatArray = FloatArray(maxColliders)
    val colliderY1: FloatArray = FloatArray(maxColliders)
    val colliderX2: FloatArray = FloatArray(maxColliders)
    val colliderY2: FloatArray = FloatArray(maxColliders)
    val colliderRadius: FloatArray = FloatArray(maxColliders)
    val colliderAngle: FloatArray = FloatArray(maxColliders)
    val colliderIsPriorityBoundary: BooleanArray = BooleanArray(maxColliders)
}

/**
 * Lightweight zero-copy view pointing directly into PhysicsWorld's owned ParticleData arrays.
 */
class RenderSnapshot(
    val renderPosX: FloatArray,
    val renderPosY: FloatArray,
    val radius: FloatArray,
    val colorPacked: IntArray,
    val flags: ByteArray,
    var activeCount: Int = 0
)

data class PhysicsMetrics(
    val physicsStepMs: Float = 0f,
    val substepsExecuted: Int = 0,
    val droppedSimulationTime: Float = 0f,
    val isSimulationSlowdown: Boolean = false,
    val maxOverlap: Float = 0f,
    val avgOverlap: Float = 0f,
    val maxSpeed: Float = 0f,
    val boundaryPenetration: Float = 0f
)

data class RenderMetrics(
    val cpuSubmitMs: Float = 0f,
    val gpuFrameMs: Float = -1f,
    val isGpuTimingSupported: Boolean = false,
    val p50FrameMs: Float = 0f,
    val p95FrameMs: Float = 0f,
    val p99FrameMs: Float = 0f,
    val sampleCount: Int = 0
)
