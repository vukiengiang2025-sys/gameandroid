package com.example.features.sandbox

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.ElementalReactionSolver
import com.example.core.physics.ElementalTypes
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.simulation.IGameplayMode
import com.example.core.simulation.ReplayMetadataDelegate
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class SandboxTool {
    SPAWN,
    WALL,
    BLACK_HOLE,
    REPULSOR,
    PORTAL_A_B
}

enum class SandboxElement(val isProLockedByDefault: Boolean) {
    CLASSIC(false),
    WATER(false),
    FIRE(false),
    ACID(true),
    ICE(true)
}

/**
 * Mode 4 - Creator Sandbox + Elemental Alchemy (Phase 5 & Phase 8B):
 * Interactive physics playground supporting:
 * - Touch/swipe particle emitter (Classic or Elemental: Water, Fire, Acid, Ice)
 * - Freehand wall segments (TYPE_LINE) with Undo, Clear & Acid corrosion on non-priority walls
 * - Up to 4 Gravity Wells (Black Hole) or Repulsors
 * - Unidirectional Portal Pair A -> B preserving velocity with anti-loop cooldown & replication
 * - Real-time restitution & snapshot metadata restoration for Exact State Replay
 * Zero heap allocations inside onPreStep(), onPostStep(), and buildColliders().
 */
class SandboxMode(
    val initialParticles: Int = 180,
    val maxParticlesBudget: Int = 35_000,
    val maxSnapshotSlots: Int = 15
) : IGameplayMode, ReplayMetadataDelegate {

    // User-drawn TYPE_LINE walls (preallocated SoA)
    val wallX1 = FloatArray(MAX_WALLS)
    val wallY1 = FloatArray(MAX_WALLS)
    val wallX2 = FloatArray(MAX_WALLS)
    val wallY2 = FloatArray(MAX_WALLS)
    val wallIsPriority = BooleanArray(MAX_WALLS)
    var wallCount: Int = 0
        private set

    // Preallocated scratch mask for zero-alloc Acid wall removal
    private val corrodedWallMask = BooleanArray(MAX_WALLS)

    // Up to 4 Gravity Wells / Repulsors (preallocated SoA)
    val wellX = FloatArray(MAX_WELLS)
    val wellY = FloatArray(MAX_WELLS)
    val wellIsRepulsor = BooleanArray(MAX_WELLS)
    var wellCount: Int = 0
        private set
    private var wellNextOverwriteIdx: Int = 0

    // Portal Pair A -> B
    var hasPortalA: Boolean = false
        private set
    var portalAX: Float = 28f
        private set
    var portalAY: Float = 66f
        private set

    var hasPortalB: Boolean = false
        private set
    var portalBX: Float = 72f
        private set
    var portalBY: Float = 32f
        private set
    var portalRadius: Float = DEFAULT_PORTAL_RADIUS
        private set
    private var nextPortalIsB: Boolean = false

    // Real-time creator parameters
    var restitution: Float = 0.78f
        private set
    var portalReplicationFactor: Int = 1
        set(value) {
            field = value.coerceIn(1, 3)
        }
    var selectedSpawnColorIndex: Int = 0
    var selectedElement: SandboxElement = SandboxElement.CLASSIC
        set(value) {
            field = value
            if (value != SandboxElement.CLASSIC) {
                hasElementalParticles = true
            }
        }

    var hasElementalParticles: Boolean = false
        private set

    val elementalSolver = ElementalReactionSolver()

    // Telemetry / test observability counters
    var totalPortalsTriggered: Int = 0
        private set

    // Per-particle portal cooldowns (preallocated on setup)
    private var portalCooldowns: FloatArray = FloatArray(0)

    // Preallocated per-snapshot metadata slots for Exact State Replay synchronization
    private val snapWallCount = IntArray(maxSnapshotSlots)
    private val snapWallX1 = Array(maxSnapshotSlots) { FloatArray(MAX_WALLS) }
    private val snapWallY1 = Array(maxSnapshotSlots) { FloatArray(MAX_WALLS) }
    private val snapWallX2 = Array(maxSnapshotSlots) { FloatArray(MAX_WALLS) }
    private val snapWallY2 = Array(maxSnapshotSlots) { FloatArray(MAX_WALLS) }
    private val snapWallPriority = Array(maxSnapshotSlots) { BooleanArray(MAX_WALLS) }

    private val snapWellCount = IntArray(maxSnapshotSlots)
    private val snapWellNextOverwrite = IntArray(maxSnapshotSlots)
    private val snapWellX = Array(maxSnapshotSlots) { FloatArray(MAX_WELLS) }
    private val snapWellY = Array(maxSnapshotSlots) { FloatArray(MAX_WELLS) }
    private val snapWellRepulsor = Array(maxSnapshotSlots) { BooleanArray(MAX_WELLS) }

    private val snapHasPortalA = BooleanArray(maxSnapshotSlots)
    private val snapPortalAX = FloatArray(maxSnapshotSlots)
    private val snapPortalAY = FloatArray(maxSnapshotSlots)
    private val snapHasPortalB = BooleanArray(maxSnapshotSlots)
    private val snapPortalBX = FloatArray(maxSnapshotSlots)
    private val snapPortalBY = FloatArray(maxSnapshotSlots)
    private val snapNextPortalIsB = BooleanArray(maxSnapshotSlots)
    private val snapRestitution = FloatArray(maxSnapshotSlots) { 0.78f }
    private val snapReplicationFactor = IntArray(maxSnapshotSlots) { 1 }
    private val snapHasElemental = BooleanArray(maxSnapshotSlots)

    override fun onSetup(world: PhysicsWorld) {
        wallCount = 0
        wellCount = 0
        wellNextOverwriteIdx = 0
        hasPortalA = false
        hasPortalB = false
        nextPortalIsB = false
        totalPortalsTriggered = 0
        restitution = 0.78f
        portalReplicationFactor = 1
        hasElementalParticles = (selectedElement != SandboxElement.CLASSIC)

        val data = world.particleData
        data.enableSpawnGenerationExtension()
        data.enableLifeExtension()
        if (portalCooldowns.size != data.maxParticles) {
            portalCooldowns = FloatArray(data.maxParticles)
        } else {
            portalCooldowns.fill(0f)
        }

        configureSandboxTypeTable(world)

        val count = initialParticles.coerceAtMost(data.maxParticles)
        if (count <= 0) return

        val physicalFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()
        val glowFlag = (physicalFlag.toInt() or ParticleData.FLAG_GLOW.toInt()).toByte()
        val genArr = data.spawnGeneration
        val cols = 18
        val classicType = if (data.typeCount > ElementalTypes.TYPE_COUNT) {
            ElementalTypes.TYPE_COUNT.toByte()
        } else {
            0
        }

        for (i in 0 until count) {
            val idx = data.allocateParticle()
            if (idx < 0) break

            val c = i % cols
            val r = i / cols
            val px = 22f + c * 3.2f
            val py = 58f + r * 2.8f

            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = ((i % 7) - 3) * 2.4f
            data.velY[idx] = -2f + (i % 5) * 0.6f
            data.radius[idx] = 0.30f
            data.particleType[idx] = classicType
            data.colorPacked[idx] = CREATOR_PALETTE[i % CREATOR_PALETTE.size]
            data.flags[idx] = if (i % 4 == 0) glowFlag else physicalFlag
            if (genArr != null) genArr[idx] = 0
            portalCooldowns[idx] = 0f
        }
    }

    override fun onPreStep(world: PhysicsWorld, dt: Float) {
        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val limit = data.highWaterCount
        val hasWells = wellCount > 0

        for (i in 0 until limit) {
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0) continue

            if (i < portalCooldowns.size && portalCooldowns[i] > 0f) {
                val nextCd = portalCooldowns[i] - dt
                portalCooldowns[i] = if (nextCd > 0f) nextCd else 0f
            }

            if (hasWells && (f and physicalBit) != 0) {
                val px = data.posX[i]
                val py = data.posY[i]
                var ax = 0f
                var ay = 0f

                for (w in 0 until wellCount) {
                    val dx = wellX[w] - px
                    val dy = wellY[w] - py
                    val distSq = dx * dx + dy * dy
                    val dist = sqrt(distSq).coerceAtLeast(0.25f)
                    val dirX = dx / dist
                    val dirY = dy / dist

                    val sign = if (wellIsRepulsor[w]) -1f else 1f
                    val strength = if (wellIsRepulsor[w]) REPULSOR_STRENGTH else BLACK_HOLE_STRENGTH
                    val accel = (sign * strength / (distSq + WELL_SOFTENING_SQ))
                        .coerceIn(-MAX_WELL_ACCEL, MAX_WELL_ACCEL)
                    ax += dirX * accel
                    ay += dirY * accel
                }

                data.velX[i] += ax * dt
                data.velY[i] += ay * dt
            }
        }

        if (hasElementalParticles) {
            elementalSolver.stepElementalForcesAndLifetimes(data, dt)
        }
    }

    override fun onPostStep(world: PhysicsWorld, events: CollisionEventBuffer) {
        val data = world.particleData

        // Elemental reactions + Acid corrosion on non-priority walls
        if (hasElementalParticles) {
            elementalSolver.processCollisions(data, world.colliders, events)
            val corrodedCount = elementalSolver.corrodedColliderCount
            if (corrodedCount > 0 && wallCount > 0) {
                for (w in 0 until wallCount) {
                    corrodedWallMask[w] = false
                }
                var anyRemoved = false
                for (c in 0 until corrodedCount) {
                    val idx = elementalSolver.corrodedColliderIndices[c]
                    if (idx in 0 until wallCount && !wallIsPriority[idx]) {
                        corrodedWallMask[idx] = true
                        anyRemoved = true
                    }
                }
                if (anyRemoved) {
                    var write = 0
                    for (read in 0 until wallCount) {
                        if (!corrodedWallMask[read]) {
                            if (write != read) {
                                wallX1[write] = wallX1[read]
                                wallY1[write] = wallY1[read]
                                wallX2[write] = wallX2[read]
                                wallY2[write] = wallY2[read]
                                wallIsPriority[write] = wallIsPriority[read]
                            }
                            write++
                        }
                    }
                    wallCount = write
                    world.colliders.clear()
                    buildColliders(world.colliders)
                }
            }
        }

        if (!hasPortalA || !hasPortalB) return

        val genArr = data.spawnGeneration
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val glowBit = ParticleData.FLAG_GLOW.toInt()

        val rSq = portalRadius * portalRadius
        val limit = data.highWaterCount
        val cap = maxParticlesBudget.coerceAtMost(data.maxParticles)
        val reps = portalReplicationFactor
        var spawnsRemaining = MAX_PORTAL_SPAWNS_PER_STEP

        for (i in 0 until limit) {
            val f = data.flags[i].toInt()
            if ((f and activeBit) == 0 || (f and physicalBit) == 0) continue
            if (i < portalCooldowns.size && portalCooldowns[i] > 0f) continue

            val dx = data.posX[i] - portalAX
            val dy = data.posY[i] - portalAY
            val distSq = dx * dx + dy * dy
            if (distSq > rSq) continue

            val targetX = (portalBX + dx * 0.45f).coerceIn(2f, world.worldWidth - 2f)
            val targetY = (portalBY + dy * 0.45f).coerceIn(2f, world.worldHeight - 2f)
            data.posX[i] = targetX
            data.posY[i] = targetY
            data.renderPosX[i] = targetX
            data.renderPosY[i] = targetY
            data.flags[i] = (f or glowBit).toByte()
            if (i < portalCooldowns.size) {
                portalCooldowns[i] = PORTAL_COOLDOWN_SEC
            }
            totalPortalsTriggered++

            if (reps > 1 && spawnsRemaining > 0 && data.activeCount < cap) {
                val clonesToSpawn = reps - 1
                val vx = data.velX[i]
                val vy = data.velY[i]
                val pRad = data.radius[i]
                val pType = data.particleType[i]
                val pColor = data.colorPacked[i]
                val nextGen = if (genArr != null) {
                    (genArr[i] + 1).coerceAtMost(Short.MAX_VALUE.toInt()).toShort()
                } else {
                    1.toShort()
                }

                for (c in 0 until clonesToSpawn) {
                    if (data.activeCount >= cap || spawnsRemaining <= 0) break
                    val child = data.allocateParticle()
                    if (child < 0) break

                    val angle = (i + c * 2.1f) * 1.13f
                    val offset = pRad * 1.4f
                    val cx = (targetX + cos(angle) * offset).coerceIn(2f, world.worldWidth - 2f)
                    val cy = (targetY + sin(angle) * offset).coerceIn(2f, world.worldHeight - 2f)

                    data.posX[child] = cx
                    data.posY[child] = cy
                    data.renderPosX[child] = cx
                    data.renderPosY[child] = cy
                    data.velX[child] = vx
                    data.velY[child] = vy
                    data.radius[child] = pRad
                    data.particleType[child] = pType
                    data.colorPacked[child] = pColor
                    data.flags[child] = (activeBit or physicalBit or glowBit).toByte()
                    if (genArr != null) genArr[child] = nextGen
                    if (child < portalCooldowns.size) {
                        portalCooldowns[child] = PORTAL_COOLDOWN_SEC
                    }
                    spawnsRemaining--
                }
            }
        }
    }

    override fun buildColliders(outColliders: ColliderBuffer) {
        for (i in 0 until wallCount) {
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = wallX1[i],
                y1Val = wallY1[i],
                x2Val = wallX2[i],
                y2Val = wallY2[i],
                radiusVal = WALL_HALF_THICKNESS,
                priorityBoundary = wallIsPriority[i]
            )
        }
    }

    // --- Creator Tool Operations (invoked on Physics/GLThread) ---

    fun emitParticles(
        world: PhysicsWorld,
        worldX: Float,
        worldY: Float,
        velX: Float,
        velY: Float,
        count: Int = 12,
        spreadRadius: Float = 1.6f
    ): Int {
        return emitElementParticles(
            world = world,
            element = selectedElement,
            worldX = worldX,
            worldY = worldY,
            velX = velX,
            velY = velY,
            count = count,
            spreadRadius = spreadRadius
        )
    }

    fun emitElementParticles(
        world: PhysicsWorld,
        element: SandboxElement,
        worldX: Float,
        worldY: Float,
        velX: Float,
        velY: Float,
        count: Int = 12,
        spreadRadius: Float = 1.6f
    ): Int {
        val data = world.particleData
        val cap = maxParticlesBudget.coerceAtMost(data.maxParticles)
        val flag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt() or ParticleData.FLAG_GLOW.toInt()).toByte()
        val genArr = data.spawnGeneration
        val lifeArr = data.life

        if (element != SandboxElement.CLASSIC && !hasElementalParticles) {
            hasElementalParticles = true
            configureSandboxTypeTable(world)
        }

        val elemType: Byte = when (element) {
            SandboxElement.CLASSIC -> if (data.typeCount > ElementalTypes.TYPE_COUNT) {
                ElementalTypes.TYPE_COUNT.toByte()
            } else {
                0
            }
            SandboxElement.WATER -> ElementalTypes.TYPE_WATER
            SandboxElement.FIRE -> ElementalTypes.TYPE_FIRE
            SandboxElement.ACID -> ElementalTypes.TYPE_ACID
            SandboxElement.ICE -> ElementalTypes.TYPE_ICE
        }

        val color = if (element == SandboxElement.CLASSIC) {
            CREATOR_PALETTE[selectedSpawnColorIndex.coerceIn(0, CREATOR_PALETTE.size - 1)]
        } else {
            ElementalTypes.colorForType(elemType)
        }

        var spawned = 0
        for (k in 0 until count) {
            if (data.activeCount >= cap) break
            val idx = data.allocateParticle()
            if (idx < 0) break

            val angle = k * 2.3999632f + (data.activeCount and 7) * 0.4f
            val r = spreadRadius * (0.25f + (k % 5) * 0.18f)
            val px = (worldX + cos(angle) * r).coerceIn(1.5f, world.worldWidth - 1.5f)
            val py = (worldY + sin(angle) * r).coerceIn(1.5f, world.worldHeight - 1.5f)

            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = velX + cos(angle) * 4.5f
            data.velY[idx] = velY + sin(angle) * 4.5f
            data.radius[idx] = 0.30f
            data.particleType[idx] = elemType
            data.colorPacked[idx] = color
            data.flags[idx] = flag
            if (genArr != null) genArr[idx] = 0
            if (lifeArr != null) {
                lifeArr[idx] = if (element == SandboxElement.FIRE) 2.6f else 0f
            }
            if (idx < portalCooldowns.size) portalCooldowns[idx] = 0f
            spawned++
        }
        return spawned
    }

    fun addWall(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        priorityBoundary: Boolean = false
    ): Boolean {
        val dx = x2 - x1
        val dy = y2 - y1
        if (dx * dx + dy * dy < MIN_WALL_LENGTH_SQ) return false
        if (wallCount >= MAX_WALLS) return false

        val idx = wallCount++
        wallX1[idx] = x1
        wallY1[idx] = y1
        wallX2[idx] = x2
        wallY2[idx] = y2
        wallIsPriority[idx] = priorityBoundary
        return true
    }

    fun undoWall(): Boolean {
        if (wallCount <= 0) return false
        wallCount--
        return true
    }

    fun clearWalls() {
        wallCount = 0
    }

    fun addWell(x: Float, y: Float, isRepulsor: Boolean) {
        val slot = if (wellCount < MAX_WELLS) {
            wellCount++
        } else {
            val s = wellNextOverwriteIdx
            wellNextOverwriteIdx = (wellNextOverwriteIdx + 1) % MAX_WELLS
            s
        }
        wellX[slot] = x
        wellY[slot] = y
        wellIsRepulsor[slot] = isRepulsor
    }

    fun clearWells() {
        wellCount = 0
        wellNextOverwriteIdx = 0
    }

    fun placeNextPortal(x: Float, y: Float) {
        if (!hasPortalA || !nextPortalIsB) {
            portalAX = x
            portalAY = y
            hasPortalA = true
            nextPortalIsB = true
        } else {
            portalBX = x
            portalBY = y
            hasPortalB = true
            nextPortalIsB = false
        }
    }

    fun setPortalPair(ax: Float, ay: Float, bx: Float, by: Float, radius: Float = DEFAULT_PORTAL_RADIUS) {
        portalAX = ax
        portalAY = ay
        portalBX = bx
        portalBY = by
        portalRadius = radius.coerceAtLeast(1f)
        hasPortalA = true
        hasPortalB = true
        nextPortalIsB = false
    }

    fun clearPortals() {
        hasPortalA = false
        hasPortalB = false
        nextPortalIsB = false
    }

    fun updateRestitution(newRestitution: Float, world: PhysicsWorld) {
        restitution = newRestitution.coerceIn(0.05f, 0.99f)
        configureSandboxTypeTable(world)
    }

    private fun configureSandboxTypeTable(world: PhysicsWorld) {
        val data = world.particleData
        if (data.typeCount >= ElementalTypes.TYPE_COUNT) {
            ElementalTypes.configureTypeTable(data)
            for (t in ElementalTypes.TYPE_COUNT until data.typeCount) {
                data.setTypeProperties(
                    typeIndex = t,
                    invMass = 1.0f,
                    restitution = restitution,
                    friction = 0.04f,
                    collisionMask = 1
                )
            }
        } else {
            for (t in 0 until data.typeCount) {
                data.setTypeProperties(
                    typeIndex = t,
                    invMass = 1.0f - t * 0.04f,
                    restitution = restitution,
                    friction = 0.04f,
                    collisionMask = 1
                )
            }
        }
    }

    // --- ReplayMetadataDelegate (Zero-Allocation Snapshot Sync) ---

    override fun onCaptureSlot(slotIndex: Int) {
        if (slotIndex !in 0 until maxSnapshotSlots) return

        snapWallCount[slotIndex] = wallCount
        if (wallCount > 0) {
            System.arraycopy(wallX1, 0, snapWallX1[slotIndex], 0, wallCount)
            System.arraycopy(wallY1, 0, snapWallY1[slotIndex], 0, wallCount)
            System.arraycopy(wallX2, 0, snapWallX2[slotIndex], 0, wallCount)
            System.arraycopy(wallY2, 0, snapWallY2[slotIndex], 0, wallCount)
            System.arraycopy(wallIsPriority, 0, snapWallPriority[slotIndex], 0, wallCount)
        }

        snapWellCount[slotIndex] = wellCount
        snapWellNextOverwrite[slotIndex] = wellNextOverwriteIdx
        if (wellCount > 0) {
            System.arraycopy(wellX, 0, snapWellX[slotIndex], 0, wellCount)
            System.arraycopy(wellY, 0, snapWellY[slotIndex], 0, wellCount)
            System.arraycopy(wellIsRepulsor, 0, snapWellRepulsor[slotIndex], 0, wellCount)
        }

        snapHasPortalA[slotIndex] = hasPortalA
        snapPortalAX[slotIndex] = portalAX
        snapPortalAY[slotIndex] = portalAY
        snapHasPortalB[slotIndex] = hasPortalB
        snapPortalBX[slotIndex] = portalBX
        snapPortalBY[slotIndex] = portalBY
        snapNextPortalIsB[slotIndex] = nextPortalIsB
        snapRestitution[slotIndex] = restitution
        snapReplicationFactor[slotIndex] = portalReplicationFactor
        snapHasElemental[slotIndex] = hasElementalParticles
    }

    override fun onRestoreSlot(slotIndex: Int) {
        if (slotIndex !in 0 until maxSnapshotSlots) return

        wallCount = snapWallCount[slotIndex].coerceIn(0, MAX_WALLS)
        if (wallCount > 0) {
            System.arraycopy(snapWallX1[slotIndex], 0, wallX1, 0, wallCount)
            System.arraycopy(snapWallY1[slotIndex], 0, wallY1, 0, wallCount)
            System.arraycopy(snapWallX2[slotIndex], 0, wallX2, 0, wallCount)
            System.arraycopy(snapWallY2[slotIndex], 0, wallY2, 0, wallCount)
            System.arraycopy(snapWallPriority[slotIndex], 0, wallIsPriority, 0, wallCount)
        }

        wellCount = snapWellCount[slotIndex].coerceIn(0, MAX_WELLS)
        wellNextOverwriteIdx = snapWellNextOverwrite[slotIndex]
        if (wellCount > 0) {
            System.arraycopy(snapWellX[slotIndex], 0, wellX, 0, wellCount)
            System.arraycopy(snapWellY[slotIndex], 0, wellY, 0, wellCount)
            System.arraycopy(snapWellRepulsor[slotIndex], 0, wellIsRepulsor, 0, wellCount)
        }

        hasPortalA = snapHasPortalA[slotIndex]
        portalAX = snapPortalAX[slotIndex]
        portalAY = snapPortalAY[slotIndex]
        hasPortalB = snapHasPortalB[slotIndex]
        portalBX = snapPortalBX[slotIndex]
        portalBY = snapPortalBY[slotIndex]
        nextPortalIsB = snapNextPortalIsB[slotIndex]
        restitution = snapRestitution[slotIndex]
        portalReplicationFactor = snapReplicationFactor[slotIndex]
        hasElementalParticles = snapHasElemental[slotIndex]
    }

    companion object {
        const val MAX_WALLS = 56
        const val MAX_WELLS = 4
        const val DEFAULT_PORTAL_RADIUS = 4.5f

        private const val WALL_HALF_THICKNESS = 0.25f
        private const val MIN_WALL_LENGTH_SQ = 1.0f
        private const val BLACK_HOLE_STRENGTH = 4200f
        private const val REPULSOR_STRENGTH = 4600f
        private const val WELL_SOFTENING_SQ = 16f
        private const val MAX_WELL_ACCEL = 180f
        private const val PORTAL_COOLDOWN_SEC = 0.45f
        private const val MAX_PORTAL_SPAWNS_PER_STEP = 128

        val CREATOR_PALETTE = intArrayOf(
            0xFF00E5FF.toInt(),
            0xFFE879F9.toInt(),
            0xFFFBBF24.toInt(),
            0xFF2DD4BF.toInt(),
            0xFFFB7185.toInt()
        )
    }
}
