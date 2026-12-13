package com.example.features.destruction

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.rendering.VisualGuideOverlayBuffer
import com.example.core.simulation.DestructionSystem
import com.example.core.simulation.IGameplayMode
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

enum class DestructionStructure {
    NEON_PYRAMID,
    GLASS_TOWER,
    DIAMOND_CORE,
    PARTICLE_BRIDGE
}

enum class DestructionWeapon {
    BLACK_HOLE_BOMB,
    LASER_CUTTER,
    SHOCKWAVE_PULSE,
    METEOR_STRIKE
}

/**
 * Destruction Lab Mode (Phase 8B):
 * Builds iconic geometric multi-hundred/thousand particle structures (Pyramid, Glass Tower,
 * Diamond Core, Particle Bridge) and provides 4 interactive weapons (Black Hole Bomb,
 * Laser Cutter, Shockwave Pulse, Meteor Strike) with live Destruction % tracking.
 * Strictly zero heap allocations inside onPreStep(), onPostStep(), and buildColliders().
 */
class DestructionLabMode(
    private val destructionSystem: DestructionSystem = DestructionSystem()
) : IGameplayMode {

    var selectedStructure: DestructionStructure = DestructionStructure.NEON_PYRAMID
    var selectedWeapon: DestructionWeapon = DestructionWeapon.SHOCKWAVE_PULSE

    var initialStructureCount: Int = 0
        private set

    var destructionPercentage: Float = 0f
        private set

    // Preallocated initial anchor positions to track structural displacement
    private var anchorX: FloatArray = FloatArray(0)
    private var anchorY: FloatArray = FloatArray(0)
    private var isStructureParticle: BooleanArray = BooleanArray(0)

    // Active Black Hole Bomb state
    private var bombActive: Boolean = false
    private var bombX: Float = 50f
    private var bombY: Float = 50f
    private var bombTimer: Float = 0f

    // Active Laser Cutter beam state
    private var laserActive: Boolean = false
    private var laserX1: Float = 0f
    private var laserY1: Float = 0f
    private var laserX2: Float = 0f
    private var laserY2: Float = 0f
    private var laserTimer: Float = 0f

    // Active Meteor Strike projectile state
    private var meteorActive: Boolean = false
    private var meteorX: Float = 50f
    private var meteorY: Float = 92f
    private var meteorVelX: Float = 0f
    private var meteorVelY: Float = -80f
    private var meteorTargetY: Float = 25f

    // Transient shockwave ring visual
    private var waveVisualTimer: Float = 0f
    private var waveVisualX: Float = 50f
    private var waveVisualY: Float = 50f

    override fun onSetup(world: PhysicsWorld) {
        bombActive = false
        laserActive = false
        meteorActive = false
        waveVisualTimer = 0f
        destructionPercentage = 0f
        initialStructureCount = 0

        val data = world.particleData
        data.enableLifeExtension()
        if (anchorX.size != data.maxParticles) {
            anchorX = FloatArray(data.maxParticles)
            anchorY = FloatArray(data.maxParticles)
            isStructureParticle = BooleanArray(data.maxParticles)
        } else {
            isStructureParticle.fill(false)
        }

        for (t in 0 until data.typeCount) {
            data.setTypeProperties(t, invMass = 1.0f, restitution = 0.45f, friction = 0.22f, collisionMask = 1)
        }

        buildSelectedStructure(world)
    }

    fun triggerWeaponAt(
        world: PhysicsWorld,
        worldX: Float,
        worldY: Float,
        endX: Float = worldX,
        endY: Float = worldY
    ) {
        when (selectedWeapon) {
            DestructionWeapon.SHOCKWAVE_PULSE -> {
                fireShockwavePulse(world, worldX, worldY)
            }
            DestructionWeapon.BLACK_HOLE_BOMB -> {
                bombActive = true
                bombX = worldX
                bombY = worldY
                bombTimer = BOMB_IMPLODE_SEC
                wakeParticlesNear(world.particleData, worldX, worldY, 34f)
            }
            DestructionWeapon.LASER_CUTTER -> {
                val x1 = worldX
                val y1 = worldY
                val x2 = if (abs(endX - x1) + abs(endY - y1) < 1f) (x1 + 26f).coerceAtMost(96f) else endX
                val y2 = if (abs(endX - x1) + abs(endY - y1) < 1f) y1 else endY
                applyLaserSlice(world, x1, y1, x2, y2)
            }
            DestructionWeapon.METEOR_STRIKE -> {
                val startX = (worldX - 18f).coerceIn(8f, 92f)
                val startY = 94f
                val dx = worldX - startX
                val dy = worldY - startY
                val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                meteorActive = true
                meteorX = startX
                meteorY = startY
                meteorVelX = (dx / dist) * METEOR_SPEED
                meteorVelY = (dy / dist) * METEOR_SPEED
                meteorTargetY = worldY.coerceIn(10f, 82f)
            }
        }
    }

    private fun fireShockwavePulse(world: PhysicsWorld, x: Float, y: Float) {
        val data = world.particleData
        wakeParticlesNear(data, x, y, SHOCKWAVE_RADIUS)
        destructionSystem.energizeRadialWave(
            world = world,
            originX = x,
            originY = y,
            blastRadius = SHOCKWAVE_RADIUS,
            radialSpeedBoost = SHOCKWAVE_BOOST,
            glowColorPacked = null
        )
        destructionSystem.triggerRadialBurst(
            world = world,
            originX = x,
            originY = y,
            sparkCount = 36,
            baseSpeed = 48f,
            sparkRadius = 0.34f,
            lifeSec = 0.85f,
            colorPacked = 0xFFFB7185.toInt()
        )
        waveVisualX = x
        waveVisualY = y
        waveVisualTimer = 0.45f
    }

    private fun applyLaserSlice(world: PhysicsWorld, x1: Float, y1: Float, x2: Float, y2: Float) {
        laserActive = true
        laserX1 = x1
        laserY1 = y1
        laserX2 = x2
        laserY2 = y2
        laserTimer = 0.28f

        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val sleepingMask = ParticleData.FLAG_SLEEPING.toInt().inv()
        val glowBit = ParticleData.FLAG_GLOW.toInt()
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val velX = data.velX
        val velY = data.velY
        val colors = data.colorPacked
        val limit = data.highWaterCount

        val abx = x2 - x1
        val aby = y2 - y1
        val lenSq = (abx * abx + aby * aby).coerceAtLeast(1e-4f)
        val len = sqrt(lenSq)
        val nx = -aby / len
        val ny = abx / len
        val sliceRadiusSq = LASER_CORRIDOR_RADIUS * LASER_CORRIDOR_RADIUS
        val wakeRadiusSq = (LASER_CORRIDOR_RADIUS * 3.8f) * (LASER_CORRIDOR_RADIUS * 3.8f)

        for (i in 0 until limit) {
            val f = flags[i].toInt()
            if ((f and activeBit) == 0) continue

            val px = posX[i]
            val py = posY[i]
            val t = (((px - x1) * abx + (py - y1) * aby) / lenSq).coerceIn(0f, 1f)
            val cx = x1 + t * abx
            val cy = y1 + t * aby
            val dx = px - cx
            val dy = py - cy
            val dSq = dx * dx + dy * dy

            if (dSq <= sliceRadiusSq) {
                val side = if (dx * nx + dy * ny >= 0f) 1f else -1f
                flags[i] = ((f and sleepingMask) or glowBit).toByte()
                velX[i] += nx * side * 38f + (abx / len) * 14f
                velY[i] += ny * side * 38f + 16f
                colors[i] = 0xFFFF2E63.toInt()
            } else if (dSq <= wakeRadiusSq || (py > cy && abs(px - cx) < 12f)) {
                flags[i] = (f and sleepingMask).toByte()
            }
        }

        val midX = (x1 + x2) * 0.5f
        val midY = (y1 + y2) * 0.5f
        destructionSystem.triggerRadialBurst(
            world = world,
            originX = midX,
            originY = midY,
            sparkCount = 24,
            baseSpeed = 36f,
            sparkRadius = 0.28f,
            lifeSec = 0.55f,
            colorPacked = 0xFFFF2E63.toInt()
        )
    }

    override fun onPreStep(world: PhysicsWorld, dt: Float) {
        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val sleepingMask = ParticleData.FLAG_SLEEPING.toInt().inv()

        if (waveVisualTimer > 0f) {
            waveVisualTimer = (waveVisualTimer - dt).coerceAtLeast(0f)
        }
        if (laserActive) {
            laserTimer -= dt
            if (laserTimer <= 0f) laserActive = false
        }

        // Black Hole Bomb: implode for BOMB_IMPLODE_SEC, then detonate
        if (bombActive) {
            bombTimer -= dt
            val limit = data.highWaterCount
            val rSqMax = 40f * 40f
            for (i in 0 until limit) {
                val f = data.flags[i].toInt()
                if ((f and activeBit) == 0 || (f and physicalBit) == 0) continue
                val dx = bombX - data.posX[i]
                val dy = bombY - data.posY[i]
                val distSq = dx * dx + dy * dy
                if (distSq > rSqMax) continue
                val dist = sqrt(distSq).coerceAtLeast(0.4f)
                data.flags[i] = (f and sleepingMask).toByte()
                val pull = 2800f / (distSq + 12f)
                data.velX[i] += (dx / dist) * pull * dt
                data.velY[i] += (dy / dist) * pull * dt
            }

            if (bombTimer <= 0f) {
                bombActive = false
                fireShockwavePulse(world, bombX, bombY)
                destructionSystem.energizeRadialWave(
                    world = world,
                    originX = bombX,
                    originY = bombY,
                    blastRadius = 42f,
                    radialSpeedBoost = 64f,
                    glowColorPacked = 0xFFE879F9.toInt()
                )
            }
        }

        // Meteor Strike projectile flight + crater detonation
        if (meteorActive) {
            meteorX += meteorVelX * dt
            meteorY += meteorVelY * dt
            wakeParticlesNear(data, meteorX, meteorY, 9f)
            if (meteorY <= meteorTargetY || meteorY <= 10f) {
                meteorActive = false
                wakeParticlesNear(data, meteorX, meteorY, 30f)
                destructionSystem.energizeRadialWave(
                    world = world,
                    originX = meteorX,
                    originY = meteorY,
                    blastRadius = 30f,
                    radialSpeedBoost = 72f,
                    glowColorPacked = 0xFFF59E0B.toInt()
                )
                destructionSystem.triggerRadialBurst(
                    world = world,
                    originX = meteorX,
                    originY = meteorY,
                    sparkCount = 48,
                    baseSpeed = 54f,
                    sparkRadius = 0.36f,
                    lifeSec = 1.0f,
                    colorPacked = 0xFFFBBF24.toInt()
                )
            }
        }
    }

    override fun onPostStep(world: PhysicsWorld, events: CollisionEventBuffer) {
        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val sleepingBit = ParticleData.FLAG_SLEEPING.toInt()
        val limit = data.highWaterCount
        val total = initialStructureCount.coerceAtLeast(1)

        // Wake structure particles if any moved particle hits them
        if (events.count > 0) {
            val evCount = events.count
            val sleepingMask = sleepingBit.inv()
            for (e in 0 until evCount) {
                val a = events.particleA[e]
                val b = events.particleB[e]
                if (a in 0 until limit) {
                    data.flags[a] = (data.flags[a].toInt() and sleepingMask).toByte()
                }
                if (b in 0 until limit) {
                    data.flags[b] = (data.flags[b].toInt() and sleepingMask).toByte()
                }
            }
        }

        // Measure structural destruction % (awake + displaced > THRESHOLD_SQ or freed)
        var intact = 0
        val dispThresholdSq = DISPLACEMENT_THRESHOLD * DISPLACEMENT_THRESHOLD
        for (i in 0 until minOf(limit, anchorX.size)) {
            if (!isStructureParticle[i]) continue
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0) continue
            val dx = data.posX[i] - anchorX[i]
            val dy = data.posY[i] - anchorY[i]
            if (dx * dx + dy * dy <= dispThresholdSq) {
                intact++
            }
        }

        val destroyed = (total - intact).coerceIn(0, total)
        destructionPercentage = (destroyed.toFloat() / total.toFloat()) * 100f
    }

    override fun buildColliders(outColliders: ColliderBuffer) {
        // Raised arena floor shelf supporting structures cleanly
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_LINE,
            x1Val = 8f, y1Val = FLOOR_Y,
            x2Val = 92f, y2Val = FLOOR_Y,
            radiusVal = 0.45f,
            priorityBoundary = true
        )
    }

    fun populateGuideOverlay(outGuide: VisualGuideOverlayBuffer) {
        if (bombActive) {
            val r = 2.5f + bombTimer * 3.5f
            outGuide.addRing(bombX, bombY, r, 0.72f, 0.25f, 1.0f, 0.95f)
            outGuide.addRing(bombX, bombY, r * 0.45f, 1.0f, 0.55f, 1.0f, 0.90f)
        }
        if (laserActive) {
            outGuide.addLine(laserX1, laserY1, laserX2, laserY2, 1.0f, 0.18f, 0.45f, 0.98f)
            outGuide.addDashedLine(laserX1, laserY1 + 0.6f, laserX2, laserY2 + 0.6f, 1.0f, 0.72f, 0.82f, 0.85f, dashCount = 8)
        }
        if (meteorActive) {
            outGuide.addRing(meteorX, meteorY, 2.4f, 1.0f, 0.72f, 0.14f, 0.98f)
            outGuide.addLine(meteorX, meteorY, meteorX - meteorVelX * 0.12f, meteorY - meteorVelY * 0.12f, 1.0f, 0.45f, 0.10f, 0.90f)
        }
        if (waveVisualTimer > 0f) {
            val expand = (0.45f - waveVisualTimer) / 0.45f
            outGuide.addRing(waveVisualX, waveVisualY, 3f + expand * SHOCKWAVE_RADIUS, 0.15f, 0.94f, 1.0f, 1f - expand * 0.75f)
        }
    }

    private fun wakeParticlesNear(data: ParticleData, cx: Float, cy: Float, radius: Float) {
        val rSq = radius * radius
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val sleepingMask = ParticleData.FLAG_SLEEPING.toInt().inv()
        val limit = data.highWaterCount
        for (i in 0 until limit) {
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0) continue
            val dx = data.posX[i] - cx
            val dy = data.posY[i] - cy
            if (dx * dx + dy * dy <= rSq) {
                data.flags[i] = (f and sleepingMask).toByte()
            }
        }
    }

    private fun buildSelectedStructure(world: PhysicsWorld) {
        val data = world.particleData
        val restingFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt() or ParticleData.FLAG_SLEEPING.toInt()).toByte()
        val glowRestingFlag = (restingFlag.toInt() or ParticleData.FLAG_GLOW.toInt()).toByte()

        val spacing = 0.82f
        val rad = 0.36f

        fun spawnBlock(x: Float, y: Float, color: Int, glow: Boolean = false) {
            val idx = data.allocateParticle()
            if (idx < 0) return
            data.posX[idx] = x
            data.posY[idx] = y
            data.renderPosX[idx] = x
            data.renderPosY[idx] = y
            data.velX[idx] = 0f
            data.velY[idx] = 0f
            data.radius[idx] = rad
            data.particleType[idx] = 0
            data.colorPacked[idx] = color
            data.flags[idx] = if (glow) glowRestingFlag else restingFlag
            anchorX[idx] = x
            anchorY[idx] = y
            isStructureParticle[idx] = true
            initialStructureCount++
        }

        when (selectedStructure) {
            DestructionStructure.NEON_PYRAMID -> {
                val baseHalfSpan = 26
                for (row in 0 until 32) {
                    val halfCols = max(1, baseHalfSpan - (row * 25) / 31)
                    val py = FLOOR_Y + 0.6f + row * spacing
                    val rowColor = if (row % 5 == 0) 0xFFE879F9.toInt() else 0xFF00E5FF.toInt()
                    for (col in -halfCols..halfCols) {
                        spawnBlock(50f + col * spacing, py, rowColor, glow = (row % 6 == 0))
                    }
                }
            }
            DestructionStructure.GLASS_TOWER -> {
                for (row in 0 until 54) {
                    val py = FLOOR_Y + 0.6f + row * spacing
                    val isCrossBeam = (row % 11 == 10)
                    if (isCrossBeam) {
                        for (col in -13..13) {
                            spawnBlock(50f + col * spacing, py, 0xFF2DD4BF.toInt(), glow = true)
                        }
                    } else {
                        for (col in -13..-8) {
                            spawnBlock(50f + col * spacing, py, 0xFF38BDF8.toInt(), glow = (col == -13))
                        }
                        for (col in 8..13) {
                            spawnBlock(50f + col * spacing, py, 0xFF38BDF8.toInt(), glow = (col == 13))
                        }
                    }
                }
            }
            DestructionStructure.DIAMOND_CORE -> {
                val cx = 50f
                val cy = FLOOR_Y + 24f
                for (dy in -20..20) {
                    val span = 20 - abs(dy)
                    for (dx in -span..span) {
                        val isCore = abs(dx) + abs(dy) <= 6
                        val color = if (isCore) 0xFFFBBF24.toInt() else 0xFF818CF8.toInt()
                        spawnBlock(cx + dx * spacing, cy + dy * spacing, color, glow = isCore)
                    }
                }
            }
            DestructionStructure.PARTICLE_BRIDGE -> {
                // Left & right support piers
                for (row in 0 until 20) {
                    val py = FLOOR_Y + 0.6f + row * spacing
                    for (col in -30..-22) {
                        spawnBlock(50f + col * spacing, py, 0xFF818CF8.toInt())
                    }
                    for (col in 22..30) {
                        spawnBlock(50f + col * spacing, py, 0xFF818CF8.toInt())
                    }
                }
                // Upper suspension deck
                val deckBaseY = FLOOR_Y + 0.6f + 20 * spacing
                for (row in 0 until 8) {
                    val py = deckBaseY + row * spacing
                    for (col in -32..32) {
                        val archTrim = row == 7 || (row == 0 && col % 2 == 0)
                        val color = if (archTrim) 0xFF2DD4BF.toInt() else 0xFF00E5FF.toInt()
                        spawnBlock(50f + col * spacing, py, color, glow = archTrim)
                    }
                }
            }
        }
    }

    companion object {
        private const val FLOOR_Y = 12f
        private const val DISPLACEMENT_THRESHOLD = 9.0f
        private const val SHOCKWAVE_RADIUS = 32f
        private const val SHOCKWAVE_BOOST = 56f
        private const val BOMB_IMPLODE_SEC = 1.0f
        private const val LASER_CORRIDOR_RADIUS = 3.6f
        private const val METEOR_SPEED = 88f
    }
}
