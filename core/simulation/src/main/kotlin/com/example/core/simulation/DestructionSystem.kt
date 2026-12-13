package com.example.core.simulation

import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Object-pooled visual destruction & burst effect system operating directly on PhysicsWorld's
 * preallocated ParticleData and Tier 2 `life` buffers.
 * Strictly zero heap allocations during trigger and lifetime updates.
 */
class DestructionSystem {

    fun triggerRadialBurst(
        world: PhysicsWorld,
        originX: Float,
        originY: Float,
        sparkCount: Int,
        baseSpeed: Float = 38f,
        sparkRadius: Float = 0.34f,
        lifeSec: Float = 1.25f,
        colorPacked: Int = 0xFFFFB703.toInt()
    ): Int {
        val data = world.particleData
        data.enableLifeExtension()
        val lifeArr = data.life ?: return 0

        val visualGlowFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_GLOW.toInt()).toByte()
        val angleStep = if (sparkCount > 0) TWO_PI / sparkCount.toFloat() else 0f
        var spawned = 0

        for (k in 0 until sparkCount) {
            val idx = data.allocateParticle()
            if (idx < 0) break

            val angle = k * angleStep + (k % 5) * 0.09f
            val speedScale = 0.65f + ((k * 37) % 100) / 100f * 0.85f
            val speed = baseSpeed * speedScale
            val offset = (k % 3) * 0.25f
            val px = (originX + cos(angle) * offset).coerceIn(1f, world.worldWidth - 1f)
            val py = (originY + sin(angle) * offset).coerceIn(1f, world.worldHeight - 1f)

            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = cos(angle) * speed
            data.velY[idx] = sin(angle) * speed
            data.radius[idx] = sparkRadius * (0.75f + (k % 4) * 0.14f)
            data.colorPacked[idx] = colorPacked
            data.particleType[idx] = 0
            data.flags[idx] = visualGlowFlag
            lifeArr[idx] = lifeSec * (0.7f + (k % 5) * 0.12f)
            spawned++
        }
        return spawned
    }

    fun shatterLineCollider(
        world: PhysicsWorld,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        centerX: Float,
        centerY: Float,
        sparksPerWall: Int = 24,
        blastSpeed: Float = 32f,
        lifeSec: Float = 1.15f,
        colorPacked: Int = 0xFF38BDF8.toInt()
    ): Int {
        val data = world.particleData
        data.enableLifeExtension()
        val lifeArr = data.life ?: return 0

        val visualGlowFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_GLOW.toInt()).toByte()
        var spawned = 0
        val denom = (sparksPerWall - 1).coerceAtLeast(1).toFloat()

        for (k in 0 until sparksPerWall) {
            val idx = data.allocateParticle()
            if (idx < 0) break

            val t = k.toFloat() / denom
            val px = (x1 + (x2 - x1) * t).coerceIn(1f, world.worldWidth - 1f)
            val py = (y1 + (y2 - y1) * t).coerceIn(1f, world.worldHeight - 1f)

            val dx = px - centerX
            val dy = py - centerY
            val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-4f)
            val jitterAngle = ((k * 29) % 11 - 5) * 0.08f
            val nx = dx / dist
            val ny = dy / dist
            val c = cos(jitterAngle)
            val s = sin(jitterAngle)
            val dirX = nx * c - ny * s
            val dirY = nx * s + ny * c
            val spd = blastSpeed * (0.7f + (k % 5) * 0.16f)

            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = dirX * spd
            data.velY[idx] = dirY * spd
            data.radius[idx] = 0.30f + (k % 3) * 0.08f
            data.colorPacked[idx] = colorPacked
            data.particleType[idx] = 0
            data.flags[idx] = visualGlowFlag
            lifeArr[idx] = lifeSec * (0.8f + (k % 4) * 0.1f)
            spawned++
        }
        return spawned
    }

    fun energizeRadialWave(
        world: PhysicsWorld,
        originX: Float,
        originY: Float,
        blastRadius: Float,
        radialSpeedBoost: Float,
        glowColorPacked: Int? = null
    ) {
        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val glowBit = ParticleData.FLAG_GLOW.toInt()
        val checkRadius = blastRadius > 0f
        val rSqLimit = blastRadius * blastRadius
        val limit = data.highWaterCount

        for (i in 0 until limit) {
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0) continue

            val dx = data.posX[i] - originX
            val dy = data.posY[i] - originY
            val distSq = dx * dx + dy * dy
            if (checkRadius && distSq > rSqLimit) continue

            val dist = sqrt(distSq).coerceAtLeast(1e-4f)
            val nx = dx / dist
            val ny = dy / dist
            data.velX[i] += nx * radialSpeedBoost
            data.velY[i] += ny * radialSpeedBoost
            data.flags[i] = (f or glowBit).toByte()
            if (glowColorPacked != null) {
                data.colorPacked[i] = glowColorPacked
            }
        }
    }

    fun stepVisualLifetimes(world: PhysicsWorld, dt: Float) {
        val data = world.particleData
        val lifeArr = data.life ?: return
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val limit = data.highWaterCount
        var freedAny = false

        for (i in 0 until limit) {
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0 || (f and physicalBit) != 0) continue

            val currentLife = lifeArr[i]
            if (currentLife > 0f) {
                val nextLife = currentLife - dt
                if (nextLife <= 0f) {
                    lifeArr[i] = 0f
                    if (data.freeParticle(i)) {
                        freedAny = true
                    }
                } else {
                    lifeArr[i] = nextLife
                }
            }
        }

        if (freedAny) {
            data.compact()
        }
    }

    companion object {
        private const val TWO_PI = (2.0 * PI).toFloat()
    }
}
