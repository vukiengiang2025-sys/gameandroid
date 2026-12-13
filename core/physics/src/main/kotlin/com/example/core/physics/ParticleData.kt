package com.example.core.physics

/**
 * 2-Tier Structure-of-Arrays (SoA) container for particle state and spatial grid buffers.
 * Designed for zero-allocation physics stepping and direct GPU VBO uploads.
 */
class ParticleData(
    val maxParticles: Int = DEFAULT_MAX_PARTICLES,
    val typeCount: Int = DEFAULT_TYPE_COUNT,
    val gridWidth: Int = DEFAULT_GRID_WIDTH,
    val gridHeight: Int = DEFAULT_GRID_HEIGHT,
    enableSweptCollision: Boolean = false,
    enableSpawnGeneration: Boolean = false,
    enableLife: Boolean = false
) {
    init {
        require(maxParticles > 0) { "maxParticles must be positive, got $maxParticles" }
        require(typeCount in 1..MAX_TYPES) { "typeCount must be in 1..$MAX_TYPES, got $typeCount" }
        require(gridWidth > 0) { "gridWidth must be positive, got $gridWidth" }
        require(gridHeight > 0) { "gridHeight must be positive, got $gridHeight" }
    }

    // 1. Capacity & Lifecycle Management
    var activeCount: Int = 0
        internal set

    var highWaterCount: Int = 0
        internal set

    val freeIndices: IntArray = IntArray(maxParticles)
    var freeCount: Int = 0
        internal set

    var typeIndexFallbackCount: Long = 0L
        private set

    var lastInvalidTypeIndex: Int = -1
        private set

    // 2. Particle Core State (Tier 1 - Required for physics & render loops)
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

    // 3. Particle Type Table (Shared properties indexed by particleType)
    val typeInvMass: FloatArray = FloatArray(typeCount) { 1f }
    val typeRestitution: FloatArray = FloatArray(typeCount) { 0.5f }
    val typeFriction: FloatArray = FloatArray(typeCount) { 0.1f }
    val typeCollisionMask: IntArray = IntArray(typeCount) { 1 }

    // 4. Particle Extension State (Tier 2 - Allocated only when requested by a Mode)
    var prevPosX: FloatArray? = if (enableSweptCollision) FloatArray(maxParticles) else null
        private set
    var prevPosY: FloatArray? = if (enableSweptCollision) FloatArray(maxParticles) else null
        private set
    var spawnGeneration: ShortArray? = if (enableSpawnGeneration) ShortArray(maxParticles) else null
        private set
    var life: FloatArray? = if (enableLife) FloatArray(maxParticles) else null
        private set

    // 5. Spatial Grid Buffers (Preallocated)
    val cellHead: IntArray = IntArray(gridWidth * gridHeight) { -1 }
    val nextParticle: IntArray = IntArray(maxParticles) { -1 }

    fun enableSweptCollisionExtension() {
        if (prevPosX == null) {
            prevPosX = FloatArray(maxParticles)
        }
        if (prevPosY == null) {
            prevPosY = FloatArray(maxParticles)
        }
    }

    fun enableSpawnGenerationExtension() {
        if (spawnGeneration == null) {
            spawnGeneration = ShortArray(maxParticles)
        }
    }

    fun enableLifeExtension() {
        if (life == null) {
            life = FloatArray(maxParticles)
        }
    }

    /**
     * Validates a type table index per DATA_MODEL.md.
     * If out of bounds, records the error and falls back to index 0 without allocating.
     */
    fun resolveSafeTypeIndex(typeIndex: Int): Int {
        if (typeIndex in 0 until typeCount) {
            return typeIndex
        }
        typeIndexFallbackCount++
        lastInvalidTypeIndex = typeIndex
        return 0
    }

    fun setTypeProperties(
        typeIndex: Int,
        invMass: Float,
        restitution: Float,
        friction: Float,
        collisionMask: Int
    ) {
        val safeIdx = resolveSafeTypeIndex(typeIndex)
        typeInvMass[safeIdx] = invMass
        typeRestitution[safeIdx] = restitution.coerceIn(0f, 1f)
        typeFriction[safeIdx] = friction
        typeCollisionMask[safeIdx] = collisionMask
    }

    fun getTypeInvMass(typeIndex: Int): Float = typeInvMass[resolveSafeTypeIndex(typeIndex)]

    fun getTypeRestitution(typeIndex: Int): Float = typeRestitution[resolveSafeTypeIndex(typeIndex)]

    fun getTypeFriction(typeIndex: Int): Float = typeFriction[resolveSafeTypeIndex(typeIndex)]

    fun getTypeCollisionMask(typeIndex: Int): Int = typeCollisionMask[resolveSafeTypeIndex(typeIndex)]

    /**
     * Allocates a particle slot from the free-list if available, otherwise advances highWaterCount.
     * Returns -1 when maxParticles capacity is reached.
     */
    fun allocateParticle(): Int {
        val index = if (freeCount > 0) {
            freeIndices[--freeCount]
        } else if (highWaterCount < maxParticles) {
            highWaterCount++
        } else {
            return -1
        }
        flags[index] = FLAG_ACTIVE
        nextParticle[index] = -1
        spawnGeneration?.set(index, 0)
        life?.set(index, 0f)
        activeCount++
        return index
    }

    /**
     * Releases an active particle index back into freeIndices for reuse without reallocating arrays.
     */
    fun freeParticle(index: Int): Boolean {
        if (index !in 0 until highWaterCount) return false
        val currentFlags = flags[index].toInt()
        if ((currentFlags and FLAG_ACTIVE.toInt()) == 0) return false

        flags[index] = 0
        velX[index] = 0f
        velY[index] = 0f
        nextParticle[index] = -1
        if (freeCount < freeIndices.size) {
            freeIndices[freeCount++] = index
        }
        activeCount--
        return true
    }

    /**
     * Compacts active particles into the contiguous range [0, activeCount) via swap-and-pop
     * so physics and rendering loops can iterate linearly without checking holes.
     */
    fun compact() {
        if (freeCount == 0 && highWaterCount == activeCount) return

        var writeIdx = 0
        var readIdx = highWaterCount - 1
        while (writeIdx < readIdx) {
            while (writeIdx < readIdx && (flags[writeIdx].toInt() and FLAG_ACTIVE.toInt()) != 0) {
                writeIdx++
            }
            while (writeIdx < readIdx && (flags[readIdx].toInt() and FLAG_ACTIVE.toInt()) == 0) {
                readIdx--
            }
            if (writeIdx < readIdx) {
                copySlot(src = readIdx, dst = writeIdx)
                flags[readIdx] = 0
                nextParticle[readIdx] = -1
                writeIdx++
                readIdx--
            }
        }
        highWaterCount = activeCount
        freeCount = 0
    }

    fun clear() {
        for (i in 0 until highWaterCount) {
            flags[i] = 0
            nextParticle[i] = -1
        }
        for (c in cellHead.indices) {
            cellHead[c] = -1
        }
        activeCount = 0
        highWaterCount = 0
        freeCount = 0
    }

    private fun copySlot(src: Int, dst: Int) {
        posX[dst] = posX[src]
        posY[dst] = posY[src]
        renderPosX[dst] = renderPosX[src]
        renderPosY[dst] = renderPosY[src]
        velX[dst] = velX[src]
        velY[dst] = velY[src]
        radius[dst] = radius[src]
        colorPacked[dst] = colorPacked[src]
        particleType[dst] = particleType[src]
        flags[dst] = flags[src]
        nextParticle[dst] = nextParticle[src]

        prevPosX?.let { it[dst] = it[src] }
        prevPosY?.let { it[dst] = it[src] }
        spawnGeneration?.let { it[dst] = it[src] }
        life?.let { it[dst] = it[src] }
    }

    companion object {
        const val DEFAULT_MAX_PARTICLES = 50_000
        const val DEFAULT_TYPE_COUNT = 4
        const val DEFAULT_GRID_WIDTH = 128
        const val DEFAULT_GRID_HEIGHT = 128
        const val MAX_TYPES = 32

        const val FLAG_ACTIVE: Byte = 1
        const val FLAG_PHYSICAL: Byte = 2
        const val FLAG_SLEEPING: Byte = 4
        const val FLAG_GLOW: Byte = 8
    }
}
