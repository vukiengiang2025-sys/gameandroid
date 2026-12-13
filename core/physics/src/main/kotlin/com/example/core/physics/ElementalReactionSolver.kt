package com.example.core.physics

/**
 * Zero-allocation elemental reaction processor operating directly on ParticleData,
 * ColliderBuffer, and CollisionEventBuffer.
 *
 * Reactions:
 * - FIRE + WATER -> STEAM (upward lift, life decay)
 * - ICE + WATER -> WATER freezes into ICE
 * - FIRE + ICE -> ICE melts into WATER, FIRE becomes STEAM
 * - ACID + non-ACID/non-STEAM particle -> both corrode into short-lived smoke/dissolve
 * - ACID + non-priority collider (isPriorityBoundary == false) -> marks collider corroded and turns acid into smoke.
 *   Priority boundaries (isPriorityBoundary == true) and outer world bounds (-1) are NEVER corroded.
 */
class ElementalReactionSolver(
    maxCorrodedCollidersPerStep: Int = DEFAULT_CORRODED_CAPACITY
) {
    val corrodedColliderIndices = IntArray(maxCorrodedCollidersPerStep)
    var corrodedColliderCount: Int = 0
        private set

    var reactionsTriggered: Long = 0L
        private set

    fun processCollisions(
        data: ParticleData,
        colliders: ColliderBuffer,
        events: CollisionEventBuffer
    ) {
        corrodedColliderCount = 0
        if (events.count <= 0) return

        data.enableLifeExtension()
        val lifeArr = data.life ?: return
        val flags = data.flags
        val types = data.particleType
        val colors = data.colorPacked
        val velX = data.velX
        val velY = data.velY

        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val glowBit = ParticleData.FLAG_GLOW.toInt()
        val eventCount = events.count
        var freedAny = false

        for (e in 0 until eventCount) {
            val a = events.particleA[e]
            val b = events.particleB[e]
            val cIdx = events.colliderIndex[e]

            if (a !in 0 until data.highWaterCount) continue
            val fa = flags[a].toInt()
            if ((fa and activeBit) == 0 || (fa and physicalBit) == 0) continue
            val typeA = types[a]

            if (b < 0) {
                // Particle vs Collider interaction
                if (typeA == ElementalTypes.TYPE_ACID && cIdx in 0 until colliders.count) {
                    if (!colliders.isPriorityBoundary[cIdx]) {
                        recordCorrodedCollider(cIdx)
                        convertToSmoke(a, flags, types, colors, velX, velY, lifeArr)
                        reactionsTriggered++
                    }
                }
                continue
            }

            if (b !in 0 until data.highWaterCount) continue
            val fb = flags[b].toInt()
            if ((fb and activeBit) == 0 || (fb and physicalBit) == 0) continue
            val typeB = types[b]
            if (typeA == typeB) continue

            // 1. ACID + non-ACID (except STEAM) -> corrodes both
            if (typeA == ElementalTypes.TYPE_ACID || typeB == ElementalTypes.TYPE_ACID) {
                val otherType = if (typeA == ElementalTypes.TYPE_ACID) typeB else typeA
                if (otherType != ElementalTypes.TYPE_STEAM) {
                    convertToSmoke(a, flags, types, colors, velX, velY, lifeArr)
                    if (data.freeParticle(b)) {
                        freedAny = true
                    }
                    reactionsTriggered++
                    continue
                }
            }

            // 2. FIRE + WATER -> STEAM
            if ((typeA == ElementalTypes.TYPE_FIRE && typeB == ElementalTypes.TYPE_WATER) ||
                (typeA == ElementalTypes.TYPE_WATER && typeB == ElementalTypes.TYPE_FIRE)
            ) {
                convertToSteam(a, flags, types, colors, velY, lifeArr, activeBit, physicalBit)
                if (data.freeParticle(b)) {
                    freedAny = true
                }
                reactionsTriggered++
                continue
            }

            // 3. ICE + WATER -> WATER freezes into ICE
            if (typeA == ElementalTypes.TYPE_ICE && typeB == ElementalTypes.TYPE_WATER) {
                types[b] = ElementalTypes.TYPE_ICE
                colors[b] = ElementalTypes.COLOR_ICE
                flags[b] = (activeBit or physicalBit).toByte()
                velX[b] *= 0.45f
                velY[b] *= 0.45f
                reactionsTriggered++
                continue
            } else if (typeA == ElementalTypes.TYPE_WATER && typeB == ElementalTypes.TYPE_ICE) {
                types[a] = ElementalTypes.TYPE_ICE
                colors[a] = ElementalTypes.COLOR_ICE
                flags[a] = (activeBit or physicalBit).toByte()
                velX[a] *= 0.45f
                velY[a] *= 0.45f
                reactionsTriggered++
                continue
            }

            // 4. FIRE + ICE -> melts ICE to WATER and turns FIRE to STEAM
            if (typeA == ElementalTypes.TYPE_FIRE && typeB == ElementalTypes.TYPE_ICE) {
                convertToSteam(a, flags, types, colors, velY, lifeArr, activeBit, physicalBit)
                types[b] = ElementalTypes.TYPE_WATER
                colors[b] = ElementalTypes.COLOR_WATER
                flags[b] = (activeBit or physicalBit or glowBit).toByte()
                reactionsTriggered++
            } else if (typeA == ElementalTypes.TYPE_ICE && typeB == ElementalTypes.TYPE_FIRE) {
                types[a] = ElementalTypes.TYPE_WATER
                colors[a] = ElementalTypes.COLOR_WATER
                flags[a] = (activeBit or physicalBit or glowBit).toByte()
                convertToSteam(b, flags, types, colors, velY, lifeArr, activeBit, physicalBit)
                reactionsTriggered++
            }
        }

        if (freedAny) {
            data.compact()
        }
    }

    /**
     * Applies buoyancy lift and finite lifetimes to FIRE, STEAM, and visual smoke particles.
     */
    fun stepElementalForcesAndLifetimes(data: ParticleData, dt: Float) {
        val lifeArr = data.life ?: return
        val flags = data.flags
        val types = data.particleType
        val velX = data.velX
        val velY = data.velY
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val limit = data.highWaterCount
        var freedAny = false

        for (i in 0 until limit) {
            val f = flags[i].toInt()
            if ((f and activeBit) == 0) continue

            when (types[i]) {
                ElementalTypes.TYPE_FIRE -> {
                    velY[i] += FIRE_UPWARD_ACCEL * dt
                    velX[i] *= (1f - 0.8f * dt).coerceAtLeast(0f)
                    val rem = lifeArr[i]
                    if (rem > 0f) {
                        val next = rem - dt
                        if (next <= 0f) {
                            lifeArr[i] = 0f
                            if (data.freeParticle(i)) freedAny = true
                        } else {
                            lifeArr[i] = next
                        }
                    }
                }
                ElementalTypes.TYPE_STEAM -> {
                    velY[i] += STEAM_UPWARD_ACCEL * dt
                    val rem = lifeArr[i]
                    if (rem > 0f) {
                        val next = rem - dt
                        if (next <= 0f) {
                            lifeArr[i] = 0f
                            if (data.freeParticle(i)) freedAny = true
                        } else {
                            lifeArr[i] = next
                        }
                    }
                }
            }
        }

        if (freedAny) {
            data.compact()
        }
    }

    private fun convertToSteam(
        idx: Int,
        flags: ByteArray,
        types: ByteArray,
        colors: IntArray,
        velY: FloatArray,
        lifeArr: FloatArray,
        activeBit: Int,
        physicalBit: Int
    ) {
        types[idx] = ElementalTypes.TYPE_STEAM
        colors[idx] = ElementalTypes.COLOR_STEAM
        flags[idx] = (activeBit or physicalBit).toByte()
        velY[idx] = (velY[idx] * 0.25f) + 16f
        lifeArr[idx] = STEAM_LIFE_SEC
    }

    private fun convertToSmoke(
        idx: Int,
        flags: ByteArray,
        types: ByteArray,
        colors: IntArray,
        velX: FloatArray,
        velY: FloatArray,
        lifeArr: FloatArray
    ) {
        types[idx] = ElementalTypes.TYPE_STEAM
        colors[idx] = ElementalTypes.COLOR_SMOKE
        flags[idx] = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_GLOW.toInt()).toByte()
        velX[idx] *= 0.25f
        velY[idx] = 10f
        lifeArr[idx] = SMOKE_LIFE_SEC
    }

    private fun recordCorrodedCollider(colliderIdx: Int) {
        for (k in 0 until corrodedColliderCount) {
            if (corrodedColliderIndices[k] == colliderIdx) return
        }
        if (corrodedColliderCount < corrodedColliderIndices.size) {
            corrodedColliderIndices[corrodedColliderCount++] = colliderIdx
        }
    }

    companion object {
        private const val DEFAULT_CORRODED_CAPACITY = 64
        private const val FIRE_UPWARD_ACCEL = 36f
        private const val STEAM_UPWARD_ACCEL = 30f
        private const val STEAM_LIFE_SEC = 2.2f
        private const val SMOKE_LIFE_SEC = 0.45f
    }
}
