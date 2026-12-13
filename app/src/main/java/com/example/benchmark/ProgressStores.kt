package com.example.benchmark

import android.content.Context
import com.example.features.daily.DailyScoreStore

/**
 * Persists earned 1-3 stars per Campaign Puzzle level (Levels 1-15) using SharedPreferences.
 */
class PuzzleProgressStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getStars(levelNumber: Int): Int {
        return prefs.getInt(starKey(levelNumber), 0).coerceIn(0, 3)
    }

    fun saveStarsIfHigher(levelNumber: Int, stars: Int): Boolean {
        val clamped = stars.coerceIn(0, 3)
        val current = getStars(levelNumber)
        if (clamped > current) {
            prefs.edit().putInt(starKey(levelNumber), clamped).apply()
            return true
        }
        return false
    }

    fun getAllStars(levelCount: Int = 15): List<Int> {
        return List(levelCount) { idx -> getStars(idx + 1) }
    }

    fun totalStars(levelCount: Int = 15): Int {
        var sum = 0
        for (lvl in 1..levelCount) {
            sum += getStars(lvl)
        }
        return sum
    }

    companion object {
        private const val PREFS_NAME = "particlelab_puzzle_progress"
        private fun starKey(levelNumber: Int) = "puzzle_stars_lv_$levelNumber"
    }
}

/**
 * Persists Daily Challenge best scores keyed by epochDay using SharedPreferences.
 */
class DailyChallengePrefsStore(context: Context) : DailyScoreStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getBestScore(epochDay: Long): Int {
        return prefs.getInt(scoreKey(epochDay), 0).coerceAtLeast(0)
    }

    override fun saveBestScoreIfHigher(epochDay: Long, score: Int): Boolean {
        val safeScore = score.coerceAtLeast(0)
        val current = getBestScore(epochDay)
        if (safeScore > current) {
            prefs.edit().putInt(scoreKey(epochDay), safeScore).apply()
            return true
        }
        return false
    }

    companion object {
        private const val PREFS_NAME = "particlelab_daily_scores"
        private fun scoreKey(epochDay: Long) = "daily_best_$epochDay"
    }
}
