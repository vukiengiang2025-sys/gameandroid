package com.example.features.sweeping

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.simulation.DestructionSystem
import com.example.core.simulation.IGameplayMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Mode 2 - Sweeping Multiplier:
 * Closed square chamber with an oscillating bottom sweeping arc (TYPE_ARC).
 * Particles crossing the sweep zone duplicate (with per-particle cooldown) until hitting
 * [destructionThreshold], triggering DestructionSystem to shatter the chamber walls and release
 * all particles outward.
 */
class SweepingMultiplierMode(
    val initialParticles: Int = 120,
    val destructionThreshold: Int = 25_000,
    val maxPhysicalParticles: Int = 12_000,
    private val destructionSystem: DestructionSystem = DestructionSystem()
) : IGameplayMode {

    private var elapsedTime: Float = 0f
    private var physicalCount: Int = 0
    private var cooldowns: FloatArray = FloatArray(0)

    var isDestroyed: Boolean = false
        private set

    var sweepCenterX: Float = 50f
        private set
    val sweepCenterY: Float = 22f

    override fun onSetup(world: PhysicsWorld) {
        elapsedTime = 0f
        physicalCount = 0
        isDestroyed = false
        sweepCenterX = 50f

        val data = world.particleData
        data.enableSpawnGenerationExtension()
        data.enableLifeExtension()
        val genArr = data.spawnGeneration
        if (cooldowns.size != data.maxParticles) {
            cooldowns = FloatArray(data.maxParticles)
        } else {
            cooldowns.fill(0f)
        }

        data.setTypeProperties(0, invMass = 1f, restitution = 0.82f, friction = 0.03f, collisionMask = 1)
        data.setTypeProperties(1, invMass = 0.95f, restitution = 0.86f, friction = 0.03f, collisionMask = 1)

        val physicalFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()
        val count = initialParticles.coerceAtMost(data.maxParticles)
        val cols = 15

        for (i in 0 until count) {
            val idx = data.allocateParticle()
            if (idx < 0) break

            val c = i % cols
            val r = i / cols
            val px = 22f + c * 4.0f
            val py = 36f + r * 3.5f

            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = ((i % 7) - 3) * 3.5f
            data.velY[idx] = -6f
            data.radius[idx] = 0.24f
            data.particleType[idx] = (i % 2).toByte()
            data.colorPacked[idx] = SWEEP_PALETTE[0]
            data.flags[idx] = physicalFlag
            if (genArr != null) genArr[idx] = 0
            cooldowns[idx] = 0.1f
            physicalCount++
        }
    }

    override fun onPreStep(world: PhysicsWorld, dt: Float) {
        elapsedTime += dt
        sweepCenterX = 50f + 24f * sin(elapsedTime * 2.2f)

        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val limit = data.highWaterCount

        for (i in 0 until limit) {
            if ((data.flags[i].toInt() and activeBit) == 0) continue
            if (cooldowns[i] > 0f) {
                cooldowns[i] = (cooldowns[i] - dt).coerceAtLeast(0f)
            }
        }
    }

    override fun onPostStep(world: PhysicsWorld, events: CollisionEventBuffer) {
        val data = world.particleData
        val genArr = data.spawnGeneration ?: return

        if (!isDestroyed && data.activeCount >= destructionThreshold) {
            triggerChamberDestruction(world)
            return
        }
        if (isDestroyed) return

        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val glowBit = ParticleData.FLAG_GLOW.toInt()

        val initialLimit = data.highWaterCount
        val cap = destructionThreshold.coerceAtMost(data.maxParticles)
        val sweepRadiusSq = SWEEP_ZONE_RADIUS * SWEEP_ZONE_RADIUS
        var spawnedThisStep = 0

        for (i in 0 until initialLimit) {
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0 || (f and physicalBit) == 0) continue
            if (cooldowns[i] > 0f) continue

            val dx = data.posX[i] - sweepCenterX
            val dy = data.posY[i] - sweepCenterY
            if (dx * dx + dy * dy > sweepRadiusSq) continue

            if (data.activeCount >= cap || spawnedThisStep >= MAX_SPAWNS_PER_STEP) {
                break
            }

            val child = data.allocateParticle()
            if (child < 0) break

            val nextGen = (genArr[i] + 1).coerceAtMost(Short.MAX_VALUE.toInt()).toShort()
            val color = SWEEP_PALETTE[nextGen.toInt() % SWEEP_PALETTE.size]
            val spreadAngle = ((i % 9) - 4) * 0.22f
            val px = (data.posX[i] + sin(spreadAngle) * 0.45f).coerceIn(CHAMBER_MIN_X + 1f, CHAMBER_MAX_X - 1f)
            val py = (data.posY[i] + 0.5f).coerceIn(CHAMBER_MIN_Y + 1f, CHAMBER_MAX_Y - 1f)

            data.posX[child] = px
            data.posY[child] = py
            data.renderPosX[child] = px
            data.renderPosY[child] = py
            data.velX[child] = data.velX[i] * 0.7f + sin(spreadAngle) * 18f
            data.velY[child] = 20f + cos(spreadAngle) * 12f
            data.radius[child] = data.radius[i]
            data.particleType[child] = data.particleType[i]
            data.colorPacked[child] = color
            genArr[child] = nextGen
            cooldowns[child] = DUPLICATION_COOLDOWN_SEC

            if (physicalCount < maxPhysicalParticles) {
                data.flags[child] = (activeBit or physicalBit).toByte()
                physicalCount++
            } else {
                data.flags[child] = (activeBit or glowBit).toByte()
            }

            // Keep parent bouncing upward out of sweep zone
            data.velY[i] = kotlin.math.max(data.velY[i], 14f)
            data.colorPacked[i] = color
            genArr[i] = nextGen
            cooldowns[i] = DUPLICATION_COOLDOWN_SEC
            spawnedThisStep++
        }

        if (!isDestroyed && data.activeCount >= destructionThreshold) {
            triggerChamberDestruction(world)
        }
    }

    override fun buildColliders(outColliders: ColliderBuffer) {
        if (isDestroyed) return

        // Closed inner chamber (priority boundaries)
        outColliders.addCollider(
            ColliderBuffer.TYPE_LINE,
            CHAMBER_MIN_X, CHAMBER_MIN_Y, CHAMBER_MIN_X, CHAMBER_MAX_Y,
            priorityBoundary = true
        )
        outColliders.addCollider(
            ColliderBuffer.TYPE_LINE,
            CHAMBER_MAX_X, CHAMBER_MIN_Y, CHAMBER_MAX_X, CHAMBER_MAX_Y,
            priorityBoundary = true
        )
        outColliders.addCollider(
            ColliderBuffer.TYPE_LINE,
            CHAMBER_MIN_X, CHAMBER_MIN_Y, CHAMBER_MAX_X, CHAMBER_MIN_Y,
            priorityBoundary = true
        )
        outColliders.addCollider(
            ColliderBuffer.TYPE_LINE,
            CHAMBER_MIN_X, CHAMBER_MAX_Y, CHAMBER_MAX_X, CHAMBER_MAX_Y,
            priorityBoundary = true
        )

        // Sweeping bottom arc multiplier
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_ARC,
            x1Val = sweepCenterX,
            y1Val = sweepCenterY,
            x2Val = PI.toFloat() * 0.85f,
            y2Val = 0.6f,
            radiusVal = 11f,
            angleVal = PI.toFloat() * 1.075f,
            priorityBoundary = false
        )
    }

    private fun triggerChamberDestruction(world: PhysicsWorld) {
        isDestroyed = true
        world.colliders.clear()
        val cx = (CHAMBER_MIN_X + CHAMBER_MAX_X) * 0.5f
        val cy = (CHAMBER_MIN_Y + CHAMBER_MAX_Y) * 0.5f

        destructionSystem.shatterLineCollider(
            world, CHAMBER_MIN_X, CHAMBER_MIN_Y, CHAMBER_MIN_X, CHAMBER_MAX_Y, cx, cy,
            sparksPerWall = 28, blastSpeed = 34f, colorPacked = 0xFF38BDF8.toInt()
        )
        destructionSystem.shatterLineCollider(
            world, CHAMBER_MAX_X, CHAMBER_MIN_Y, CHAMBER_MAX_X, CHAMBER_MAX_Y, cx, cy,
            sparksPerWall = 28, blastSpeed = 34f, colorPacked = 0xFF38BDF8.toInt()
        )
        destructionSystem.shatterLineCollider(
            world, CHAMBER_MIN_X, CHAMBER_MIN_Y, CHAMBER_MAX_X, CHAMBER_MIN_Y, cx, cy,
            sparksPerWall = 28, blastSpeed = 34f, colorPacked = 0xFF00E5FF.toInt()
        )
        destructionSystem.shatterLineCollider(
            world, CHAMBER_MIN_X, CHAMBER_MAX_Y, CHAMBER_MAX_X, CHAMBER_MAX_Y, cx, cy,
            sparksPerWall = 28, blastSpeed = 34f, colorPacked = 0xFFC084FC.toInt()
        )
        destructionSystem.energizeRadialWave(
            world = world,
            originX = cx,
            originY = cy,
            blastRadius = 0f,
            radialSpeedBoost = 32f
        )
    }

    companion object {
        private const val CHAMBER_MIN_X = 14f
        private const val CHAMBER_MAX_X = 86f
        private const val CHAMBER_MIN_Y = 12f
        private const val CHAMBER_MAX_Y = 88f
        private const val SWEEP_ZONE_RADIUS = 12.5f
        private const val DUPLICATION_COOLDOWN_SEC = 0.36f
        private const val MAX_SPAWNS_PER_STEP = 192

        private val SWEEP_PALETTE = intArrayOf(
            0xFF38BDF8.toInt(),
            0xFF2DD4BF.toInt(),
            0xFF818CF8.toInt(),
            0xFFE879F9.toInt(),
            0xFFFBBF24.toInt(),
            0xFFF43F5E.toInt()
        )
    }
}
