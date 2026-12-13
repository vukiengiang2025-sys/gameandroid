package com.example.features.puzzle

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.rendering.VisualGuideOverlayBuffer
import com.example.core.simulation.IGameplayMode
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Campaign Puzzle Mode (Phase 8A):
 * - Spawns particles from level emitter up to totalParticlesToSpawn
 * - Allows player to draw obstacle walls within maxInkLength ink budget
 * - Supports static walls, rotating dynamic bars, 2x multiplier gates, red hazard zones, and fixed portals
 * - Evaluates PuzzleGoalZone (80% target held for 2.0s) and awards 1-3 stars from remaining ink
 * - Zero heap allocations inside onPreStep(), onPostStep(), and buildColliders()
 */
class PuzzleMode(
    initialLevelNumber: Int = 1
) : IGameplayMode {

    var currentLevel: PuzzleLevelDefinition = BuiltInPuzzleCatalog.getLevel(initialLevelNumber)
        private set

    val goalZone = PuzzleGoalZone()

    // Player-drawn ink walls (preallocated SoA)
    val inkWallX1 = FloatArray(MAX_INK_WALLS)
    val inkWallY1 = FloatArray(MAX_INK_WALLS)
    val inkWallX2 = FloatArray(MAX_INK_WALLS)
    val inkWallY2 = FloatArray(MAX_INK_WALLS)
    val inkWallLen = FloatArray(MAX_INK_WALLS)
    var inkWallCount: Int = 0
        private set

    var remainingInk: Float = 0f
        private set

    var showHint: Boolean = false
        private set

    var earnedStars: Int = 0
        private set

    var spawnedCount: Int = 0
        private set

    var elapsedTime: Float = 0f
        private set

    private var spawnAccumulator: Float = 0f
    private var cooldowns: FloatArray = FloatArray(0)
    private var maxParticleCap: Int = 4000

    fun selectLevel(levelNumber: Int) {
        currentLevel = BuiltInPuzzleCatalog.getLevel(levelNumber)
        showHint = false
    }

    fun activateHint() {
        showHint = true
    }

    fun applyHintWallsForTestOrAssist(): Boolean {
        clearInkWalls()
        var allAdded = true
        for (seg in currentLevel.hintSegments) {
            if (!tryAddInkSegment(seg.x1, seg.y1, seg.x2, seg.y2)) {
                allAdded = false
            }
        }
        return allAdded
    }

    fun tryAddInkSegment(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        if (inkWallCount >= MAX_INK_WALLS) return false
        val len = hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
        if (len < MIN_INK_SEGMENT_LENGTH) return false
        if (remainingInk < MIN_INK_SEGMENT_LENGTH) return false

        val finalX2: Float
        val finalY2: Float
        val usedLen: Float
        if (len <= remainingInk) {
            finalX2 = x2
            finalY2 = y2
            usedLen = len
        } else {
            val scale = remainingInk / len
            finalX2 = x1 + (x2 - x1) * scale
            finalY2 = y1 + (y2 - y1) * scale
            usedLen = remainingInk
        }

        val idx = inkWallCount++
        inkWallX1[idx] = x1
        inkWallY1[idx] = y1
        inkWallX2[idx] = finalX2
        inkWallY2[idx] = finalY2
        inkWallLen[idx] = usedLen
        remainingInk = (remainingInk - usedLen).coerceAtLeast(0f)
        return true
    }

    fun undoInkWall(): Boolean {
        if (inkWallCount <= 0) return false
        inkWallCount--
        remainingInk = (remainingInk + inkWallLen[inkWallCount]).coerceAtMost(currentLevel.maxInkLength)
        return true
    }

    fun clearInkWalls() {
        inkWallCount = 0
        remainingInk = currentLevel.maxInkLength
    }

    fun computeStars(): Int {
        if (!goalZone.isCompleted) return 0
        val maxInk = currentLevel.maxInkLength.coerceAtLeast(1f)
        val frac = (remainingInk / maxInk).coerceIn(0f, 1f)
        return when {
            frac >= currentLevel.threeStarMinRemainingFraction -> 3
            frac >= currentLevel.twoStarMinRemainingFraction -> 2
            else -> 1
        }
    }

    override fun onSetup(world: PhysicsWorld) {
        val lvl = currentLevel
        inkWallCount = 0
        remainingInk = lvl.maxInkLength
        earnedStars = 0
        spawnedCount = 0
        elapsedTime = 0f
        spawnAccumulator = 0f
        showHint = false

        goalZone.configure(
            x = lvl.goalX,
            y = lvl.goalY,
            width = lvl.goalWidth,
            height = lvl.goalHeight,
            targetPct = lvl.targetPercentage,
            holdSeconds = lvl.holdDurationSeconds,
            inverted = lvl.invertedCup
        )

        val data = world.particleData
        data.enableSpawnGenerationExtension()
        data.enableLifeExtension()
        maxParticleCap = min(data.maxParticles, lvl.totalParticlesToSpawn * 4)

        if (cooldowns.size != data.maxParticles) {
            cooldowns = FloatArray(data.maxParticles)
        } else {
            cooldowns.fill(0f)
        }

        for (t in 0 until data.typeCount) {
            data.setTypeProperties(t, invMass = 1.0f, restitution = 0.42f, friction = 0.015f, collisionMask = 1)
        }
    }

    override fun onPreStep(world: PhysicsWorld, dt: Float) {
        elapsedTime += dt
        val lvl = currentLevel
        val data = world.particleData

        // Decrement gate/portal cooldowns
        val limit = data.highWaterCount
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        for (i in 0 until limit) {
            if ((data.flags[i].toInt() and activeBit) == 0) continue
            if (i < cooldowns.size && cooldowns[i] > 0f) {
                val next = cooldowns[i] - dt
                cooldowns[i] = if (next > 0f) next else 0f
            }
        }

        // Emit stream from puzzle nozzle up to totalParticlesToSpawn
        if (spawnedCount < lvl.totalParticlesToSpawn && data.activeCount < maxParticleCap) {
            spawnAccumulator += lvl.spawnRatePerSec * dt
            val physFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt() or ParticleData.FLAG_GLOW.toInt()).toByte()
            val genArr = data.spawnGeneration

            while (spawnAccumulator >= 1f && spawnedCount < lvl.totalParticlesToSpawn && data.activeCount < maxParticleCap) {
                spawnAccumulator -= 1f
                val idx = data.allocateParticle()
                if (idx < 0) break

                val jitter = ((spawnedCount % 7) - 3) * 0.42f
                val px = (lvl.emitterX + jitter).coerceIn(2f, world.worldWidth - 2f)
                val py = lvl.emitterY.coerceIn(2f, world.worldHeight - 2f)

                data.posX[idx] = px
                data.posY[idx] = py
                data.renderPosX[idx] = px
                data.renderPosY[idx] = py
                data.velX[idx] = lvl.emitterVelX + jitter * 1.4f
                data.velY[idx] = lvl.emitterVelY
                data.radius[idx] = PARTICLE_RADIUS
                data.particleType[idx] = 0
                data.colorPacked[idx] = PUZZLE_PALETTE[spawnedCount % PUZZLE_PALETTE.size]
                data.flags[idx] = physFlag
                if (genArr != null) genArr[idx] = 0
                if (idx < cooldowns.size) cooldowns[idx] = 0f
                spawnedCount++
            }
        }
    }

    override fun onPostStep(world: PhysicsWorld, events: CollisionEventBuffer) {
        val lvl = currentLevel
        val data = world.particleData
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val velX = data.velX
        val velY = data.velY
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val glowBit = ParticleData.FLAG_GLOW.toInt()
        val genArr = data.spawnGeneration
        val hazards = lvl.hazardZones
        val gates = lvl.multiplierGates
        val portals = lvl.portals

        var freedAny = false
        val initialLimit = data.highWaterCount

        for (i in 0 until initialLimit) {
            val f = flags[i].toInt()
            if ((f and activeBit) == 0 || (f and physicalBit) == 0) continue

            val px = posX[i]
            val py = posY[i]

            // 1. Red Hazard Zones destroy touching particles
            var destroyedByHazard = false
            for (h in hazards.indices) {
                val hz = hazards[h]
                if (px >= hz.x && px <= hz.x + hz.width && py >= hz.y && py <= hz.y + hz.height) {
                    if (data.freeParticle(i)) {
                        freedAny = true
                    }
                    destroyedByHazard = true
                    break
                }
            }
            if (destroyedByHazard) continue

            val onCooldown = i < cooldowns.size && cooldowns[i] > 0f
            if (onCooldown) continue

            // 2. Fixed Portals (A -> B)
            var teleported = false
            for (p in portals.indices) {
                val portal = portals[p]
                val dx = px - portal.ax
                val dy = py - portal.ay
                val rSq = portal.radius * portal.radius
                if (dx * dx + dy * dy <= rSq) {
                    val tx = (portal.bx + dx * 0.4f).coerceIn(2f, world.worldWidth - 2f)
                    val ty = (portal.by + dy * 0.4f).coerceIn(2f, world.worldHeight - 2f)
                    posX[i] = tx
                    posY[i] = ty
                    data.renderPosX[i] = tx
                    data.renderPosY[i] = ty
                    flags[i] = (f or glowBit).toByte()
                    if (i < cooldowns.size) cooldowns[i] = GATE_PORTAL_COOLDOWN_SEC
                    teleported = true
                    break
                }
            }
            if (teleported) continue

            // 3. Multiplier Gates (2x)
            for (g in gates.indices) {
                val gate = gates[g]
                if (distSqToSegment(px, py, gate.x1, gate.y1, gate.x2, gate.y2) <= GATE_TRIGGER_RADIUS_SQ) {
                    if (i < cooldowns.size) cooldowns[i] = GATE_PORTAL_COOLDOWN_SEC
                    val clones = (gate.factor - 1).coerceIn(1, 2)
                    for (c in 0 until clones) {
                        if (data.activeCount >= maxParticleCap) break
                        val child = data.allocateParticle()
                        if (child < 0) break

                        val cx = (px + (c + 1) * 0.5f).coerceIn(2f, world.worldWidth - 2f)
                        val cy = (py + 0.35f).coerceIn(2f, world.worldHeight - 2f)
                        posX[child] = cx
                        posY[child] = cy
                        data.renderPosX[child] = cx
                        data.renderPosY[child] = cy
                        velX[child] = velX[i] + (if (c % 2 == 0) 2.2f else -2.2f)
                        velY[child] = velY[i]
                        data.radius[child] = data.radius[i]
                        data.particleType[child] = data.particleType[i]
                        data.colorPacked[child] = MULTIPLIED_COLOR
                        flags[child] = (activeBit or physicalBit or glowBit).toByte()
                        if (genArr != null) {
                            genArr[child] = ((genArr[i] + 1).coerceAtMost(Short.MAX_VALUE.toInt())).toShort()
                        }
                        if (child < cooldowns.size) cooldowns[child] = GATE_PORTAL_COOLDOWN_SEC
                    }
                    break
                }
            }
        }

        if (freedAny) {
            data.compact()
        }

        // Evaluate Goal Zone completion against targetPercentage of emitted particles
        goalZone.evaluate(
            data = data,
            referenceTotalParticles = lvl.totalParticlesToSpawn,
            dt = PhysicsWorld.FIXED_DT
        )
        if (goalZone.isCompleted && earnedStars == 0) {
            earnedStars = computeStars()
        }
    }

    override fun buildColliders(outColliders: ColliderBuffer) {
        val lvl = currentLevel

        // Goal Catch Cup walls (Priority boundaries)
        goalZone.buildCupColliders(outColliders)

        // Level static obstacle walls
        val statics = lvl.staticWalls
        for (i in statics.indices) {
            val w = statics[i]
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = w.x1, y1Val = w.y1,
                x2Val = w.x2, y2Val = w.y2,
                radiusVal = WALL_HALF_THICKNESS,
                priorityBoundary = true
            )
        }

        // Dynamic rotating obstacle bars
        val bars = lvl.rotatingBars
        for (i in bars.indices) {
            val bar = bars[i]
            val ang = bar.initialAngle + elapsedTime * bar.angularSpeed
            val dx = cos(ang) * bar.halfLength
            val dy = sin(ang) * bar.halfLength
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = bar.centerX - dx,
                y1Val = bar.centerY - dy,
                x2Val = bar.centerX + dx,
                y2Val = bar.centerY + dy,
                radiusVal = 0.4f,
                priorityBoundary = false
            )
        }

        // Player-drawn ink walls
        for (i in 0 until inkWallCount) {
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = inkWallX1[i], y1Val = inkWallY1[i],
                x2Val = inkWallX2[i], y2Val = inkWallY2[i],
                radiusVal = WALL_HALF_THICKNESS,
                priorityBoundary = true
            )
        }
    }

    fun populateGuideOverlay(outGuide: VisualGuideOverlayBuffer) {
        val lvl = currentLevel

        // Emitter nozzle ring
        outGuide.addRing(lvl.emitterX, lvl.emitterY, 2.2f, 0.22f, 0.88f, 1.0f, 0.92f)

        // Goal Catch Cup indicator + inner fill level
        val fillRatio = if (goalZone.requiredCount > 0) {
            (goalZone.collectedCount.toFloat() / goalZone.requiredCount.toFloat()).coerceIn(0f, 1f)
        } else 0f
        outGuide.addGoalZone(
            minX = goalZone.goalX,
            minY = goalZone.goalY,
            maxX = goalZone.goalX + goalZone.goalWidth,
            maxY = goalZone.goalY + goalZone.goalHeight,
            fillFraction = fillRatio,
            isCompleted = goalZone.isCompleted
        )

        // Pulsing Red Hazard Zones
        val pulse = 0.65f + 0.30f * sin(elapsedTime * 5.2f)
        for (h in lvl.hazardZones.indices) {
            val hz = lvl.hazardZones[h]
            outGuide.addHazardZone(
                minX = hz.x,
                minY = hz.y,
                maxX = hz.x + hz.width,
                maxY = hz.y + hz.height,
                pulseIntensity = pulse
            )
        }

        // Multiplier Gates (bright cyan/gold bars)
        for (g in lvl.multiplierGates.indices) {
            val gate = lvl.multiplierGates[g]
            outGuide.addLine(gate.x1, gate.y1, gate.x2, gate.y2, 0.98f, 0.80f, 0.20f, 0.92f)
        }

        // Fixed Portals
        for (p in lvl.portals.indices) {
            val portal = lvl.portals[p]
            outGuide.addRing(portal.ax, portal.ay, portal.radius, 0.08f, 0.94f, 1.0f, 0.95f)
            outGuide.addRing(portal.bx, portal.by, portal.radius, 0.98f, 0.28f, 0.82f, 0.95f)
            outGuide.addDashedLine(portal.ax, portal.ay, portal.bx, portal.by, 0.55f, 0.72f, 1.0f, 0.42f, dashCount = 6)
        }

        // Rewarded Hint Ghost Line (dashed glowing golden line)
        if (showHint) {
            for (s in lvl.hintSegments.indices) {
                val seg = lvl.hintSegments[s]
                outGuide.addDashedLine(seg.x1, seg.y1, seg.x2, seg.y2, 1.0f, 0.88f, 0.25f, 0.95f, dashCount = 9)
            }
        }
    }

    private fun distSqToSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val abx = x2 - x1
        val aby = y2 - y1
        val lenSq = abx * abx + aby * aby
        if (lenSq <= 1e-6f) {
            val dx = px - x1
            val dy = py - y1
            return dx * dx + dy * dy
        }
        val t = (((px - x1) * abx + (py - y1) * aby) / lenSq).coerceIn(0f, 1f)
        val cx = x1 + t * abx
        val cy = y1 + t * aby
        val dx = px - cx
        val dy = py - cy
        return dx * dx + dy * dy
    }

    companion object {
        const val MAX_INK_WALLS = 32
        private const val MIN_INK_SEGMENT_LENGTH = 1.2f
        private const val WALL_HALF_THICKNESS = 0.28f
        private const val PARTICLE_RADIUS = 0.30f
        private const val GATE_TRIGGER_RADIUS_SQ = 4.0f
        private const val GATE_PORTAL_COOLDOWN_SEC = 0.50f
        private const val MULTIPLIED_COLOR = 0xFFFBBF24.toInt()

        private val PUZZLE_PALETTE = intArrayOf(
            0xFF22D3EE.toInt(),
            0xFF38BDF8.toInt(),
            0xFF2DD4BF.toInt(),
            0xFF818CF8.toInt()
        )
    }
}
