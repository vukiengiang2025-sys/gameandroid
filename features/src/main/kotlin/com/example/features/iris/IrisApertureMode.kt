package com.example.features.iris

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.simulation.DestructionSystem
import com.example.core.simulation.IGameplayMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Mode 1 - Iris Aperture:
 * Circular containment boundary with 6 rotating dynamic shutter blades oscillating via sin(time).
 * Particles crossing the central aperture replicate (incrementing spawnGeneration) with
 * expanding shockwave color shifts and automatic Physical->Visual capping to preserve 60 FPS.
 */
class IrisApertureMode(
    val initialParticles: Int = 360,
    val maxPhysicalParticles: Int = 10_000,
    val maxTotalParticles: Int = 28_000,
    private val destructionSystem: DestructionSystem = DestructionSystem()
) : IGameplayMode {

    private var elapsedTime: Float = 0f
    private var physicalCount: Int = 0
    private var shockwaveCooldown: Float = 0f
    private var waveIndex: Int = 0
    private var cooldowns: FloatArray = FloatArray(0)

    var totalDuplications: Int = 0
        private set

    override fun onSetup(world: PhysicsWorld) {
        elapsedTime = 0f
        physicalCount = 0
        shockwaveCooldown = 0f
        waveIndex = 0
        totalDuplications = 0

        val data = world.particleData
        data.enableSpawnGenerationExtension()
        data.enableLifeExtension()
        val genArr = data.spawnGeneration
        if (cooldowns.size != data.maxParticles) {
            cooldowns = FloatArray(data.maxParticles)
        } else {
            cooldowns.fill(0f)
        }

        data.setTypeProperties(0, invMass = 1f, restitution = 0.85f, friction = 0.02f, collisionMask = 1)
        data.setTypeProperties(1, invMass = 0.9f, restitution = 0.88f, friction = 0.02f, collisionMask = 1)

        val physicalFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()
        val center = 50f
        val count = initialParticles.coerceAtMost(data.maxParticles)

        for (i in 0 until count) {
            val idx = data.allocateParticle()
            if (idx < 0) break

            val theta = i * GOLDEN_ANGLE
            val radial = 14f + (i.toFloat() / count.toFloat()) * 27f
            val px = center + cos(theta) * radial
            val py = center + sin(theta) * radial
            val tangentSpeed = 16f + (i % 7) * 2.5f

            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = -sin(theta) * tangentSpeed
            data.velY[idx] = cos(theta) * tangentSpeed
            data.radius[idx] = 0.28f
            data.particleType[idx] = (i % 2).toByte()
            data.colorPacked[idx] = SHOCKWAVE_PALETTE[0]
            data.flags[idx] = physicalFlag
            if (genArr != null) genArr[idx] = 0
            cooldowns[idx] = 0.3f
            physicalCount++
        }
    }

    override fun onPreStep(world: PhysicsWorld, dt: Float) {
        elapsedTime += dt
        if (shockwaveCooldown > 0f) {
            shockwaveCooldown = (shockwaveCooldown - dt).coerceAtLeast(0f)
        }

        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val limit = data.highWaterCount
        val center = 50f

        // Gentle radial breathing + orbital swirl driving particles through the iris core
        val radialPull = 14f * sin(elapsedTime * 1.15f) + 8f
        for (i in 0 until limit) {
            if ((data.flags[i].toInt() and activeBit) == 0) continue

            if (cooldowns[i] > 0f) {
                cooldowns[i] = (cooldowns[i] - dt).coerceAtLeast(0f)
            }

            val dx = center - data.posX[i]
            val dy = center - data.posY[i]
            val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(0.5f)
            val nx = dx / dist
            val ny = dy / dist
            val tx = -ny
            val ty = nx

            data.velX[i] += (nx * radialPull + tx * 9.5f) * dt
            data.velY[i] += (ny * radialPull + ty * 9.5f) * dt
        }
    }

    override fun onPostStep(world: PhysicsWorld, events: CollisionEventBuffer) {
        val data = world.particleData
        val genArr = data.spawnGeneration ?: return
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val glowBit = ParticleData.FLAG_GLOW.toInt()

        val center = 50f
        val coreRadiusSq = CORE_ZONE_RADIUS * CORE_ZONE_RADIUS
        val totalCap = maxTotalParticles.coerceAtMost(data.maxParticles)
        val initialLimit = data.highWaterCount
        var spawnedThisStep = 0

        for (i in 0 until initialLimit) {
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0 || (f and physicalBit) == 0) continue
            if (cooldowns[i] > 0f) continue

            val dx = data.posX[i] - center
            val dy = data.posY[i] - center
            if (dx * dx + dy * dy > coreRadiusSq) continue

            if (data.activeCount >= totalCap || spawnedThisStep >= MAX_SPAWNS_PER_STEP) {
                continue
            }

            val child = data.allocateParticle()
            if (child < 0) break

            val nextGen = (genArr[i] + 1).coerceAtMost(Short.MAX_VALUE.toInt()).toShort()
            val waveColor = SHOCKWAVE_PALETTE[nextGen.toInt() % SHOCKWAVE_PALETTE.size]

            val angle = (i * 0.73f + elapsedTime * 3.1f)
            val offset = data.radius[i] * 1.4f
            val cx = (data.posX[i] + cos(angle) * offset).coerceIn(5f, 95f)
            val cy = (data.posY[i] + sin(angle) * offset).coerceIn(5f, 95f)

            data.posX[child] = cx
            data.posY[child] = cy
            data.renderPosX[child] = cx
            data.renderPosY[child] = cy
            data.velX[child] = data.velX[i] + cos(angle) * 12f
            data.velY[child] = data.velY[i] + sin(angle) * 12f
            data.radius[child] = data.radius[i]
            data.particleType[child] = data.particleType[i]
            data.colorPacked[child] = waveColor
            genArr[child] = nextGen
            cooldowns[child] = DUPLICATION_COOLDOWN_SEC

            // Automatic Physical -> Visual switch when physicalCount reaches ceiling
            if (physicalCount < maxPhysicalParticles) {
                data.flags[child] = (activeBit or physicalBit or glowBit).toByte()
                physicalCount++
            } else {
                data.flags[child] = (activeBit or glowBit).toByte()
                val lifeArr = data.life
                if (lifeArr != null) {
                    lifeArr[child] = 2.4f
                }
            }

            // Parent shockwave color update + cooldown
            genArr[i] = nextGen
            data.colorPacked[i] = waveColor
            data.flags[i] = (f or glowBit).toByte()
            cooldowns[i] = DUPLICATION_COOLDOWN_SEC

            totalDuplications++
            spawnedThisStep++
        }

        if (spawnedThisStep > 0 && shockwaveCooldown <= 0f) {
            waveIndex = (waveIndex + 1) % SHOCKWAVE_PALETTE.size
            destructionSystem.triggerRadialBurst(
                world = world,
                originX = center,
                originY = center,
                sparkCount = 18,
                baseSpeed = 28f,
                sparkRadius = 0.24f,
                lifeSec = 0.75f,
                colorPacked = SHOCKWAVE_PALETTE[waveIndex]
            )
            shockwaveCooldown = 0.45f
        }

        // Recount physicalCount conservatively if DestructionSystem compacted expired visuals
        recomputePhysicalCount(data)
    }

    override fun buildColliders(outColliders: ColliderBuffer) {
        val center = 50f
        val outerR = 46f
        val step = TWO_PI / OUTER_SEGMENTS.toFloat()

        // Outer circular arena boundary
        for (s in 0 until OUTER_SEGMENTS) {
            val a0 = s * step
            val a1 = (s + 1) * step
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = center + outerR * cos(a0),
                y1Val = center + outerR * sin(a0),
                x2Val = center + outerR * cos(a1),
                y2Val = center + outerR * sin(a1),
                priorityBoundary = true
            )
        }

        // 6 dynamic rotating iris shutter blades oscillating with sin(time)
        val aperture = 0.5f + 0.5f * sin(elapsedTime * 1.4f) // 0 = nearly closed, 1 = open
        val innerRadius = 4.5f + aperture * 16.5f
        val rotation = elapsedTime * 0.55f
        val bladeStep = TWO_PI / BLADE_COUNT.toFloat()

        for (b in 0 until BLADE_COUNT) {
            val anchorAngle = b * bladeStep + rotation
            val tipAngle = anchorAngle + 1.05f - aperture * 0.48f
            val x1 = center + 41f * cos(anchorAngle)
            val y1 = center + 41f * sin(anchorAngle)
            val x2 = center + innerRadius * cos(tipAngle)
            val y2 = center + innerRadius * sin(tipAngle)
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = x1,
                y1Val = y1,
                x2Val = x2,
                y2Val = y2,
                radiusVal = 0.35f,
                priorityBoundary = false
            )
        }
    }

    private fun recomputePhysicalCount(data: ParticleData) {
        val required = ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()
        var count = 0
        for (i in 0 until data.highWaterCount) {
            if ((data.flags[i].toInt() and required) == required) {
                count++
            }
        }
        physicalCount = count
    }

    companion object {
        private const val TWO_PI = (2.0 * PI).toFloat()
        private const val GOLDEN_ANGLE = 2.3999632f
        private const val OUTER_SEGMENTS = 24
        private const val BLADE_COUNT = 6
        private const val CORE_ZONE_RADIUS = 10.5f
        private const val DUPLICATION_COOLDOWN_SEC = 0.95f
        private const val MAX_SPAWNS_PER_STEP = 64

        private val SHOCKWAVE_PALETTE = intArrayOf(
            0xFF00E5FF.toInt(),
            0xFF818CF8.toInt(),
            0xFFE879F9.toInt(),
            0xFFFB7185.toInt(),
            0xFFFBBF24.toInt(),
            0xFF2DD4BF.toInt()
        )
    }
}
