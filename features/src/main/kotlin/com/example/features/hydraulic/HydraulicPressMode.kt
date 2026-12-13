package com.example.features.hydraulic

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
 * Mode 3 - 4-Way Hydraulic Press:
 * 4 priority TYPE_BOX pistons (Top, Bottom, Left, Right) compress particles inward toward center
 * inside a deformable circular outer boundary (24 connected TYPE_LINE segments).
 * Under extreme compression, particles ignite with FLAG_GLOW, bulge the outer ring, and when
 * internal pressure reaches critical threshold, trigger DestructionSystem for a full radial burst.
 */
class HydraulicPressMode(
    val particleCount: Int = 3_000,
    val pressSpeed: Float = 4.5f,
    val minPistonGap: Float = 10.5f,
    val criticalPressureThreshold: Float = 1.0f,
    private val destructionSystem: DestructionSystem = DestructionSystem()
) : IGameplayMode {

    private var elapsedTime: Float = 0f

    var currentGap: Float = INITIAL_GAP
        private set

    var internalPressureNorm: Float = 0f
        private set

    var isExploded: Boolean = false
        private set

    override fun onSetup(world: PhysicsWorld) {
        elapsedTime = 0f
        currentGap = INITIAL_GAP
        internalPressureNorm = 0f
        isExploded = false

        val data = world.particleData
        data.enableLifeExtension()

        data.setTypeProperties(0, invMass = 1f, restitution = 0.45f, friction = 0.06f, collisionMask = 1)
        data.setTypeProperties(1, invMass = 0.9f, restitution = 0.50f, friction = 0.06f, collisionMask = 1)

        val physicalFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()
        val count = particleCount.coerceAtMost(data.maxParticles)
        val center = 50f
        val maxSpan = INITIAL_GAP - 3.5f

        for (i in 0 until count) {
            val idx = data.allocateParticle()
            if (idx < 0) break

            val norm = (i + 0.5f) / count.toFloat()
            val r = sqrt(norm) * maxSpan
            val theta = i * GOLDEN_ANGLE
            val px = center + cos(theta) * r
            val py = center + sin(theta) * r

            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = ((i % 9) - 4) * 0.8f
            data.velY[idx] = ((i % 7) - 3) * 0.8f
            data.radius[idx] = if (count <= 4_000) 0.30f else 0.20f
            data.particleType[idx] = (i % 2).toByte()
            data.colorPacked[idx] = 0xFF38BDF8.toInt()
            data.flags[idx] = physicalFlag
        }
    }

    override fun onPreStep(world: PhysicsWorld, dt: Float) {
        elapsedTime += dt
        if (isExploded) return

        // Advance 4 pistons inward toward minPistonGap with slight rhythmic hydraulic pulse
        val targetGap = (currentGap - pressSpeed * dt).coerceAtLeast(minPistonGap)
        currentGap = targetGap
    }

    override fun onPostStep(world: PhysicsWorld, events: CollisionEventBuffer) {
        if (isExploded) return

        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val glowBit = ParticleData.FLAG_GLOW.toInt()

        // Evaluate packing pressure inside the shrinking 2*gap x 2*gap compression chamber
        val chamberArea = (2f * currentGap) * (2f * currentGap)
        val particleAreaEstimate = data.activeCount * 0.22f
        val packingPressure = (particleAreaEstimate / chamberArea.coerceAtLeast(1f))
        val strokeProgress = ((INITIAL_GAP - currentGap) / (INITIAL_GAP - minPistonGap).coerceAtLeast(1f))
            .coerceIn(0f, 1.2f)

        internalPressureNorm = (0.6f * strokeProgress + 0.4f * (packingPressure / 0.65f)).coerceIn(0f, 1.5f)

        // Energize particles under pressure with FLAG_GLOW and heat color shift
        val limit = data.highWaterCount
        val center = 50f
        val glowThresholdNorm = 0.45f
        for (i in 0 until limit) {
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0) continue

            if (internalPressureNorm >= glowThresholdNorm) {
                val dx = data.posX[i] - center
                val dy = data.posY[i] - center
                val radialFrac = (sqrt(dx * dx + dy * dy) / currentGap.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val pressureFactor = ((internalPressureNorm - 0.3f) * (1.15f - 0.3f * radialFrac)).coerceIn(0f, 1f)

                if (pressureFactor > 0.35f) {
                    data.flags[i] = (f or glowBit).toByte()
                    data.colorPacked[i] = when {
                        pressureFactor > 0.78f -> 0xFFFFF3C4.toInt()
                        pressureFactor > 0.55f -> 0xFFFF7B00.toInt()
                        else -> 0xFFE879F9.toInt()
                    }
                }
            }
        }

        if (internalPressureNorm >= criticalPressureThreshold && currentGap <= minPistonGap + 2.5f) {
            triggerPressureExplosion(world)
        }
    }

    override fun buildColliders(outColliders: ColliderBuffer) {
        if (isExploded) return

        val center = 50f
        val baseRingRadius = 45f
        val ringSegments = OUTER_RING_SEGMENTS
        val step = TWO_PI / ringSegments.toFloat()
        val maxBulge = internalPressureNorm.coerceIn(0f, 1.2f) * 3.8f

        // Deformable outer circular ring bulging radially under internal pressure
        for (s in 0 until ringSegments) {
            val a0 = s * step
            val a1 = (s + 1) * step
            val bulge0 = maxBulge * (0.65f + 0.35f * cos(a0 * 4f))
            val bulge1 = maxBulge * (0.65f + 0.35f * cos(a1 * 4f))
            val r0 = baseRingRadius + bulge0
            val r1 = baseRingRadius + bulge1

            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = center + r0 * cos(a0),
                y1Val = center + r0 * sin(a0),
                x2Val = center + r1 * cos(a1),
                y2Val = center + r1 * sin(a1),
                priorityBoundary = true
            )
        }

        // 4 Priority Hydraulic Pistons (Top, Bottom, Left, Right) extending cleanly to outer edges
        val g = currentGap
        // Top piston
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_BOX,
            x1Val = 2f,
            y1Val = center + g,
            x2Val = 98f,
            y2Val = 98f,
            priorityBoundary = true
        )
        // Bottom piston
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_BOX,
            x1Val = 2f,
            y1Val = 2f,
            x2Val = 98f,
            y2Val = center - g,
            priorityBoundary = true
        )
        // Left piston
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_BOX,
            x1Val = 2f,
            y1Val = 2f,
            x2Val = center - g,
            y2Val = 98f,
            priorityBoundary = true
        )
        // Right piston
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_BOX,
            x1Val = center + g,
            y1Val = 2f,
            x2Val = 98f,
            y2Val = 98f,
            priorityBoundary = true
        )
    }

    private fun triggerPressureExplosion(world: PhysicsWorld) {
        isExploded = true
        world.colliders.clear()
        val center = 50f

        // Shatter outer ring visual sparks
        val step = TWO_PI / 8f
        val r = 45f
        for (k in 0 until 8) {
            val a0 = k * step
            val a1 = (k + 1) * step
            destructionSystem.shatterLineCollider(
                world = world,
                x1 = center + r * cos(a0),
                y1 = center + r * sin(a0),
                x2 = center + r * cos(a1),
                y2 = center + r * sin(a1),
                centerX = center,
                centerY = center,
                sparksPerWall = 12,
                blastSpeed = 42f,
                colorPacked = 0xFFFF9E00.toInt()
            )
        }

        destructionSystem.triggerRadialBurst(
            world = world,
            originX = center,
            originY = center,
            sparkCount = 120,
            baseSpeed = 52f,
            sparkRadius = 0.36f,
            lifeSec = 1.4f,
            colorPacked = 0xFFFFE066.toInt()
        )
        destructionSystem.energizeRadialWave(
            world = world,
            originX = center,
            originY = center,
            blastRadius = 0f,
            radialSpeedBoost = 44f
        )
    }

    companion object {
        private const val INITIAL_GAP = 35f
        private const val OUTER_RING_SEGMENTS = 24
        private const val TWO_PI = (2.0 * PI).toFloat()
        private const val GOLDEN_ANGLE = 2.3999632f
    }
}
