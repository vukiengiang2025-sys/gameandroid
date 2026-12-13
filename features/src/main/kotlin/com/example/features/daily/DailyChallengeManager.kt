package com.example.features.daily

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

interface DailyScoreStore {
    fun getBestScore(epochDay: Long): Int
    fun saveBestScoreIfHigher(epochDay: Long, score: Int): Boolean
}

class InMemoryDailyScoreStore : DailyScoreStore {
    private val scores = HashMap<Long, Int>()

    override fun getBestScore(epochDay: Long): Int = scores[epochDay] ?: 0

    override fun saveBestScoreIfHigher(epochDay: Long, score: Int): Boolean {
        val prev = scores[epochDay] ?: 0
        if (score > prev) {
            scores[epochDay] = score
            return true
        }
        return false
    }
}

data class DailyChallengeConfig(
    val epochDay: Long,
    val challengeNumber: Int,
    val emitterX: Float,
    val emitterY: Float,
    val emitterVelX: Float,
    val gravityX: Float,
    val gravityY: Float,
    val goalX: Float,
    val goalY: Float,
    val goalWidth: Float,
    val goalHeight: Float,
    val hazardX: Float,
    val hazardY: Float,
    val hazardWidth: Float,
    val hazardHeight: Float,
    val bumperX: Float,
    val bumperY: Float,
    val bumperRadius: Float,
    val maxStrokeLength: Float
)

/**
 * Deterministic daily puzzle generator seeded strictly by LocalDate.toEpochDay() (Phase 8B).
 */
object DailyChallengeManager {

    fun currentEpochDay(): Long = LocalDate.now().toEpochDay()

    fun remainingSecondsUntilMidnight(now: LocalDateTime = LocalDateTime.now()): Long {
        val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay()
        return Duration.between(now, nextMidnight).seconds.coerceAtLeast(0L)
    }

    fun formatCountdownHhMmSs(remainingSeconds: Long): String {
        val safe = remainingSeconds.coerceAtLeast(0L)
        val hrs = safe / 3600L
        val mins = (safe % 3600L) / 60L
        val secs = safe % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
    }

    fun generateConfig(epochDay: Long = currentEpochDay()): DailyChallengeConfig {
        var state = epochDay * -7046029254386353131L + 0x9E3779B97F4A7C15UL.toLong()
        fun nextUnitFloat(): Float {
            state = state xor (state ushr 30)
            state *= -4658895280553007687L
            state = state xor (state ushr 27)
            state *= -7723592293110705685L
            state = state xor (state ushr 31)
            val bits = ((state ushr 40) and 0xFFFFFFL).toFloat()
            return bits / 16777215f
        }

        val leftEmitter = nextUnitFloat() < 0.5f
        val emitterX = if (leftEmitter) 16f + nextUnitFloat() * 14f else 70f + nextUnitFloat() * 14f
        val emitterY = 85f
        val emitterVelX = if (leftEmitter) 1f + nextUnitFloat() * 4f else -(1f + nextUnitFloat() * 4f)

        val goalX = if (leftEmitter) 58f + nextUnitFloat() * 16f else 10f + nextUnitFloat() * 16f
        val goalY = 12f
        val goalWidth = 22f
        val goalHeight = 16f

        val gravityX = (nextUnitFloat() - 0.5f) * 8f
        val gravityY = -20f - nextUnitFloat() * 6f

        val hazardX = 36f + nextUnitFloat() * 12f
        val hazardY = 8f + nextUnitFloat() * 8f
        val hazardWidth = 18f
        val hazardHeight = 10f

        val bumperX = 42f + nextUnitFloat() * 16f
        val bumperY = 44f + nextUnitFloat() * 14f
        val bumperRadius = 4.5f + nextUnitFloat() * 2.5f

        val maxStrokeLength = 46f + nextUnitFloat() * 12f
        val challengeNum = (epochDay - 19700L).coerceAtLeast(1L).toInt()

        return DailyChallengeConfig(
            epochDay = epochDay,
            challengeNumber = challengeNum,
            emitterX = emitterX,
            emitterY = emitterY,
            emitterVelX = emitterVelX,
            gravityX = gravityX,
            gravityY = gravityY,
            goalX = goalX,
            goalY = goalY,
            goalWidth = goalWidth,
            goalHeight = goalHeight,
            hazardX = hazardX,
            hazardY = hazardY,
            hazardWidth = hazardWidth,
            hazardHeight = hazardHeight,
            bumperX = bumperX,
            bumperY = bumperY,
            bumperRadius = bumperRadius,
            maxStrokeLength = maxStrokeLength
        )
    }
}
