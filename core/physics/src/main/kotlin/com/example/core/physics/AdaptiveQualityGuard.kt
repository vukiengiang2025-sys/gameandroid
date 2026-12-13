package com.example.core.physics

/**
 * Thermal/FPS protection guard monitoring sliding P95 frame times.
 * Automatically steps QualityTier down (HIGH -> MEDIUM -> LOW) when P95 exceeds [downgradeThresholdMs]
 * continuously for [downgradeDurationSec], and recovers smoothly with hysteresis when frame times
 * stabilize below [recoveryThresholdMs]. Never alters PhysicsWorld's fixedDt (1/120f).
 */
class AdaptiveQualityGuard(
    val downgradeThresholdMs: Float = DEFAULT_DOWNGRADE_THRESHOLD_MS,
    val downgradeDurationSec: Float = DEFAULT_DOWNGRADE_DURATION_SEC,
    val recoveryThresholdMs: Float = DEFAULT_RECOVERY_THRESHOLD_MS,
    val recoveryDurationSec: Float = DEFAULT_RECOVERY_DURATION_SEC,
    val minSamplesRequired: Int = DEFAULT_MIN_SAMPLES
) {
    var autoQualityEnabled: Boolean = true
    var currentTier: QualityTier = QualityTier.HIGH
        private set

    var overloadAccumSec: Float = 0f
        private set
    var recoveryAccumSec: Float = 0f
        private set
    var downgradeCount: Int = 0
        private set
    var upgradeCount: Int = 0
        private set

    fun setManualTier(tier: QualityTier) {
        currentTier = tier
        overloadAccumSec = 0f
        recoveryAccumSec = 0f
    }

    fun reset(initialTier: QualityTier = QualityTier.HIGH) {
        currentTier = initialTier
        overloadAccumSec = 0f
        recoveryAccumSec = 0f
        downgradeCount = 0
        upgradeCount = 0
    }

    fun update(p95FrameMs: Float, sampleCount: Int, dtSec: Float): QualityTier {
        if (!autoQualityEnabled || dtSec <= 0f || sampleCount < minSamplesRequired || p95FrameMs <= 0f) {
            return currentTier
        }

        if (p95FrameMs > downgradeThresholdMs) {
            recoveryAccumSec = 0f
            if (currentTier != QualityTier.LOW) {
                overloadAccumSec += dtSec
                if (overloadAccumSec + TIME_EPSILON >= downgradeDurationSec) {
                    currentTier = when (currentTier) {
                        QualityTier.HIGH -> QualityTier.MEDIUM
                        QualityTier.MEDIUM -> QualityTier.LOW
                        QualityTier.LOW -> QualityTier.LOW
                    }
                    overloadAccumSec = 0f
                    downgradeCount++
                }
            }
        } else if (p95FrameMs <= recoveryThresholdMs) {
            overloadAccumSec = 0f
            if (currentTier != QualityTier.HIGH) {
                recoveryAccumSec += dtSec
                if (recoveryAccumSec + TIME_EPSILON >= recoveryDurationSec) {
                    currentTier = when (currentTier) {
                        QualityTier.LOW -> QualityTier.MEDIUM
                        QualityTier.MEDIUM -> QualityTier.HIGH
                        QualityTier.HIGH -> QualityTier.HIGH
                    }
                    recoveryAccumSec = 0f
                    upgradeCount++
                }
            }
        } else {
            overloadAccumSec = 0f
            recoveryAccumSec = 0f
        }

        return currentTier
    }

    companion object {
        const val DEFAULT_DOWNGRADE_THRESHOLD_MS = 22.0f
        const val DEFAULT_DOWNGRADE_DURATION_SEC = 3.0f
        const val DEFAULT_RECOVERY_THRESHOLD_MS = 15.5f
        const val DEFAULT_RECOVERY_DURATION_SEC = 5.0f
        const val DEFAULT_MIN_SAMPLES = 30
        private const val TIME_EPSILON = 1e-4f
    }
}
