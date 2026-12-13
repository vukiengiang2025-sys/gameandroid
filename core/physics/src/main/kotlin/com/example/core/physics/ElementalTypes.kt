package com.example.core.physics

/**
 * Shared Particle Type Table definitions for Elemental Alchemy (Phase 8B).
 * Uses DATA_MODEL.md Tier 1 Particle Type Table indices [0..4] with zero allocations.
 */
object ElementalTypes {
    const val TYPE_WATER: Byte = 0
    const val TYPE_FIRE: Byte = 1
    const val TYPE_ACID: Byte = 2
    const val TYPE_ICE: Byte = 3
    const val TYPE_STEAM: Byte = 4
    const val TYPE_COUNT: Int = 5

    // Packed ARGB colors for direct VBO upload
    const val COLOR_WATER: Int = 0xFF00B4FF.toInt()
    const val COLOR_FIRE: Int = 0xFFFF6D00.toInt()
    const val COLOR_ACID: Int = 0xFF39FF14.toInt()
    const val COLOR_ICE: Int = 0xFFA5F3FC.toInt()
    const val COLOR_STEAM: Int = 0xFFE2E8F0.toInt()
    const val COLOR_SMOKE: Int = 0xFF94A3B8.toInt()

    fun configureTypeTable(data: ParticleData) {
        data.setTypeProperties(
            typeIndex = TYPE_WATER.toInt(),
            invMass = 1.0f,
            restitution = 0.22f,
            friction = 0.01f,
            collisionMask = 1
        )
        data.setTypeProperties(
            typeIndex = TYPE_FIRE.toInt(),
            invMass = 1.6f,
            restitution = 0.30f,
            friction = 0.01f,
            collisionMask = 1
        )
        data.setTypeProperties(
            typeIndex = TYPE_ACID.toInt(),
            invMass = 1.05f,
            restitution = 0.24f,
            friction = 0.02f,
            collisionMask = 1
        )
        data.setTypeProperties(
            typeIndex = TYPE_ICE.toInt(),
            invMass = 0.45f,
            restitution = 0.38f,
            friction = 0.002f,
            collisionMask = 1
        )
        data.setTypeProperties(
            typeIndex = TYPE_STEAM.toInt(),
            invMass = 1.8f,
            restitution = 0.15f,
            friction = 0.0f,
            collisionMask = 1
        )
    }

    fun colorForType(type: Byte): Int = when (type) {
        TYPE_WATER -> COLOR_WATER
        TYPE_FIRE -> COLOR_FIRE
        TYPE_ACID -> COLOR_ACID
        TYPE_ICE -> COLOR_ICE
        TYPE_STEAM -> COLOR_STEAM
        else -> COLOR_WATER
    }
}
