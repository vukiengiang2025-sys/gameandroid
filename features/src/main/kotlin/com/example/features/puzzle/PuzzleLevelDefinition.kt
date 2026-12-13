package com.example.features.puzzle

data class PuzzleWallSpec(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float
)

data class PuzzleHazardSpec(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float
)

data class PuzzleMultiplierGateSpec(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val factor: Int = 2
)

data class PuzzlePortalSpec(
    val ax: Float,
    val ay: Float,
    val bx: Float,
    val by: Float,
    val radius: Float = 5.0f
)

data class PuzzleRotatingBarSpec(
    val centerX: Float,
    val centerY: Float,
    val halfLength: Float,
    val angularSpeed: Float,
    val initialAngle: Float = 0f
)

data class PuzzleLevelDefinition(
    val levelNumber: Int,
    val title: String,
    val subtitle: String,
    val emitterX: Float,
    val emitterY: Float,
    val emitterVelX: Float = 0f,
    val emitterVelY: Float = -4f,
    val totalParticlesToSpawn: Int = 140,
    val spawnRatePerSec: Float = 75f,
    val gravityX: Float = 0f,
    val gravityY: Float = -22f,
    val goalX: Float,
    val goalY: Float,
    val goalWidth: Float = 22f,
    val goalHeight: Float = 16f,
    val invertedCup: Boolean = false,
    val targetPercentage: Float = 0.80f,
    val holdDurationSeconds: Float = 2.0f,
    val maxInkLength: Float,
    val twoStarMinRemainingFraction: Float = 0.15f,
    val threeStarMinRemainingFraction: Float = 0.35f,
    val staticWalls: List<PuzzleWallSpec> = emptyList(),
    val hazardZones: List<PuzzleHazardSpec> = emptyList(),
    val multiplierGates: List<PuzzleMultiplierGateSpec> = emptyList(),
    val portals: List<PuzzlePortalSpec> = emptyList(),
    val rotatingBars: List<PuzzleRotatingBarSpec> = emptyList(),
    val hintSegments: List<PuzzleWallSpec>
)
