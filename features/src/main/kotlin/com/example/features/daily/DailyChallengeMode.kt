package com.example.features.daily

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.rendering.VisualGuideOverlayBuffer
import com.example.core.simulation.IGameplayMode
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Daily Challenge Mode (Phase 8B):
 * - Deterministic daily layout seeded by epochDay
 * - Single-stroke wall limit (1 line stroke max per attempt)
 * - 30-second countdown capturing particles in the daily catch cup
 * - Tracks score vs persistent DailyScoreStore Best Score
 * Zero heap allocations inside onPreStep(), onPostStep(), and buildColliders().
 */
class DailyChallengeMode(
    var scoreStore: DailyScoreStore = InMemoryDailyScoreStore(),
    epochDayProvider: () -> Long = { DailyChallengeManager.currentEpochDay() }
) : IGameplayMode {

    private val dayProvider: () -> Long = epochDayProvider

    var config: DailyChallengeConfig = DailyChallengeManager.generateConfig(dayProvider())
        private set

    var timeRemainingSeconds: Float = CHALLENGE_DURATION_SECONDS
        private set

    var hasUsedSingleStroke: Boolean = false
        private set

    var strokeX1: Float = 0f
        private set
    var strokeY1: Float = 0f
        private set
    var strokeX2: Float = 0f
        private set
    var strokeY2: Float = 0f
        private set

    var score: Int = 0
        private set

    var bestScore: Int = 0
        private set

    var isNewRecord: Boolean = false
        private set

    var isFinished: Boolean = false
        private set

    private var spawnAccumulator: Float = 0f
    private var spawnedCount: Int = 0
    private var elapsedTime: Float = 0f

    fun refreshDailyConfig(epochDay: Long = dayProvider()) {
        config = DailyChallengeManager.generateConfig(epochDay)
        bestScore = scoreStore.getBestScore(config.epochDay)
    }

    fun tryCommitSingleStroke(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        if (hasUsedSingleStroke || isFinished) return false
        val len = hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
        if (len < MIN_STROKE_LENGTH) return false

        val finalX2: Float
        val finalY2: Float
        if (len <= config.maxStrokeLength) {
            finalX2 = x2
            finalY2 = y2
        } else {
            val scale = config.maxStrokeLength / len
            finalX2 = x1 + (x2 - x1) * scale
            finalY2 = y1 + (y2 - y1) * scale
        }

        strokeX1 = x1
        strokeY1 = y1
        strokeX2 = finalX2
        strokeY2 = finalY2
        hasUsedSingleStroke = true
        return true
    }

    override fun onSetup(world: PhysicsWorld) {
        refreshDailyConfig()
        timeRemainingSeconds = CHALLENGE_DURATION_SECONDS
        hasUsedSingleStroke = false
        score = 0
        isNewRecord = false
        isFinished = false
        spawnAccumulator = 0f
        spawnedCount = 0
        elapsedTime = 0f

        val data = world.particleData
        for (t in 0 until data.typeCount) {
            data.setTypeProperties(t, invMass = 1.0f, restitution = 0.56f, friction = 0.015f, collisionMask = 1)
        }
    }

    override fun onPreStep(world: PhysicsWorld, dt: Float) {
        if (isFinished) return

        elapsedTime += dt
        timeRemainingSeconds = (timeRemainingSeconds - dt).coerceAtLeast(0f)
        if (timeRemainingSeconds <= 0f) {
            isFinished = true
            if (scoreStore.saveBestScoreIfHigher(config.epochDay, score)) {
                bestScore = score
                isNewRecord = true
            }
            return
        }

        val data = world.particleData
        if (spawnedCount < MAX_DAILY_PARTICLES && data.activeCount < MAX_DAILY_PARTICLES) {
            spawnAccumulator += SPAWN_RATE_PER_SEC * dt
            val physFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt() or ParticleData.FLAG_GLOW.toInt()).toByte()

            while (spawnAccumulator >= 1f && spawnedCount < MAX_DAILY_PARTICLES && data.activeCount < MAX_DAILY_PARTICLES) {
                spawnAccumulator -= 1f
                val idx = data.allocateParticle()
                if (idx < 0) break

                val jitter = ((spawnedCount % 7) - 3) * 0.45f
                val px = (config.emitterX + jitter).coerceIn(2f, world.worldWidth - 2f)
                val py = config.emitterY

                data.posX[idx] = px
                data.posY[idx] = py
                data.renderPosX[idx] = px
                data.renderPosY[idx] = py
                data.velX[idx] = config.emitterVelX + jitter * 1.2f
                data.velY[idx] = -5f
                data.radius[idx] = 0.30f
                data.particleType[idx] = 0
                data.colorPacked[idx] = DAILY_PALETTE[spawnedCount % DAILY_PALETTE.size]
                data.flags[idx] = physFlag
                spawnedCount++
            }
        }
    }

    override fun onPostStep(world: PhysicsWorld, events: CollisionEventBuffer) {
        val data = world.particleData
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val physicalBit = ParticleData.FLAG_PHYSICAL.toInt()
        val flags = data.flags
        val posX = data.posX
        val posY = data.posY
        val limit = data.highWaterCount

        val hx1 = config.hazardX
        val hx2 = config.hazardX + config.hazardWidth
        val hy1 = config.hazardY
        val hy2 = config.hazardY + config.hazardHeight

        val gx1 = config.goalX
        val gx2 = config.goalX + config.goalWidth
        val gy1 = config.goalY
        val gy2 = config.goalY + config.goalHeight

        var insideGoal = 0
        var freedAny = false

        for (i in 0 until limit) {
            val f = flags[i].toInt()
            if ((f and activeBit) == 0 || (f and physicalBit) == 0) continue

            val px = posX[i]
            val py = posY[i]

            if (px in hx1..hx2 && py in hy1..hy2) {
                if (data.freeParticle(i)) freedAny = true
                continue
            }

            if (px in gx1..gx2 && py in gy1..gy2) {
                insideGoal++
            }
        }

        if (freedAny) {
            data.compact()
        }

        if (insideGoal > score) {
            score = insideGoal
            if (score > bestScore) {
                bestScore = score
                isNewRecord = true
                scoreStore.saveBestScoreIfHigher(config.epochDay, score)
            }
        }
    }

    override fun buildColliders(outColliders: ColliderBuffer) {
        val gx1 = config.goalX
        val gx2 = config.goalX + config.goalWidth
        val gy1 = config.goalY
        val gy2 = config.goalY + config.goalHeight

        // Goal cup walls
        outColliders.addCollider(ColliderBuffer.TYPE_LINE, gx1, gy1, gx1, gy2, radiusVal = 0.3f, priorityBoundary = true)
        outColliders.addCollider(ColliderBuffer.TYPE_LINE, gx2, gy1, gx2, gy2, radiusVal = 0.3f, priorityBoundary = true)
        outColliders.addCollider(ColliderBuffer.TYPE_LINE, gx1, gy1, gx2, gy1, radiusVal = 0.3f, priorityBoundary = true)

        // Daily circular deflector bumper
        outColliders.addCollider(
            colliderType = ColliderBuffer.TYPE_CIRCLE,
            x1Val = config.bumperX,
            y1Val = config.bumperY,
            radiusVal = config.bumperRadius,
            priorityBoundary = true
        )

        // Single-stroke player wall
        if (hasUsedSingleStroke) {
            outColliders.addCollider(
                colliderType = ColliderBuffer.TYPE_LINE,
                x1Val = strokeX1,
                y1Val = strokeY1,
                x2Val = strokeX2,
                y2Val = strokeY2,
                radiusVal = 0.3f,
                priorityBoundary = true
            )
        }
    }

    fun populateGuideOverlay(outGuide: VisualGuideOverlayBuffer) {
        outGuide.addRing(config.emitterX, config.emitterY, 2.2f, 0.98f, 0.80f, 0.22f, 0.92f)
        outGuide.addGoalZone(
            minX = config.goalX,
            minY = config.goalY,
            maxX = config.goalX + config.goalWidth,
            maxY = config.goalY + config.goalHeight,
            fillFraction = (score.toFloat() / 160f).coerceIn(0f, 1f),
            isCompleted = isFinished && score > 0
        )
        val pulse = 0.65f + 0.30f * sin(elapsedTime * 5.0f)
        outGuide.addHazardZone(
            minX = config.hazardX,
            minY = config.hazardY,
            maxX = config.hazardX + config.hazardWidth,
            maxY = config.hazardY + config.hazardHeight,
            pulseIntensity = pulse
        )
    }

    companion object {
        const val CHALLENGE_DURATION_SECONDS = 30.0f
        private const val MIN_STROKE_LENGTH = 1.5f
        private const val SPAWN_RATE_PER_SEC = 55f
        private const val MAX_DAILY_PARTICLES = 600

        private val DAILY_PALETTE = intArrayOf(
            0xFFFBBF24.toInt(),
            0xFF22D3EE.toInt(),
            0xFF2DD4BF.toInt(),
            0xFFE879F9.toInt()
        )
    }
}
