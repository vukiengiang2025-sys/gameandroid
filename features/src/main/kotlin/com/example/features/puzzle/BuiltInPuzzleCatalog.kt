package com.example.features.puzzle

/**
 * Pure Kotlin catalog of 15 progressive levels (Levels 1-15) for Campaign Puzzle Mode.
 * Zero external JSON/assets; all levels are deterministic and solvable via hintSegments within maxInkLength.
 */
object BuiltInPuzzleCatalog {

    val levels: List<PuzzleLevelDefinition> = listOf(
        // Levels 1-5: Static Obstacles & Ink Budget Mastery
        PuzzleLevelDefinition(
            levelNumber = 1,
            title = "First Funnel",
            subtitle = "Guide particles into the catch cup",
            emitterX = 26f, emitterY = 86f,
            emitterVelX = 0f, emitterVelY = -5f,
            totalParticlesToSpawn = 120,
            goalX = 62f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 95f,
            twoStarMinRemainingFraction = 0.15f,
            threeStarMinRemainingFraction = 0.35f,
            staticWalls = listOf(
                PuzzleWallSpec(48f, 12f, 48f, 26f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(18f, 66f, 68f, 34f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 2,
            title = "Canyon Bridge",
            subtitle = "Span the central pillar before the drop",
            emitterX = 20f, emitterY = 86f,
            emitterVelX = 1f, emitterVelY = -4f,
            totalParticlesToSpawn = 120,
            goalX = 66f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 100f,
            staticWalls = listOf(
                PuzzleWallSpec(48f, 0f, 48f, 40f),
                PuzzleWallSpec(86f, 34f, 94f, 48f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(14f, 68f, 74f, 44f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 3,
            title = "Ricochet Notch",
            subtitle = "Thread under the hanging gate",
            emitterX = 76f, emitterY = 86f,
            emitterVelX = -1f, emitterVelY = -4f,
            totalParticlesToSpawn = 120,
            goalX = 12f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 100f,
            staticWalls = listOf(
                PuzzleWallSpec(48f, 44f, 48f, 92f),
                PuzzleWallSpec(8f, 32f, 14f, 46f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(84f, 68f, 22f, 32f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 4,
            title = "Twin Shelf",
            subtitle = "Deflect away from the center blocker",
            emitterX = 50f, emitterY = 88f,
            emitterVelX = 0f, emitterVelY = -5f,
            totalParticlesToSpawn = 130,
            goalX = 14f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 78f,
            staticWalls = listOf(
                PuzzleWallSpec(38f, 32f, 64f, 32f),
                PuzzleWallSpec(66f, 52f, 84f, 52f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(58f, 68f, 22f, 38f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 5,
            title = "Tight Ink Canyon",
            subtitle = "Extend the existing chute with minimal ink",
            emitterX = 22f, emitterY = 86f,
            emitterVelX = 2f, emitterVelY = -4f,
            totalParticlesToSpawn = 130,
            goalX = 64f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 52f,
            twoStarMinRemainingFraction = 0.15f,
            threeStarMinRemainingFraction = 0.30f,
            staticWalls = listOf(
                PuzzleWallSpec(12f, 68f, 46f, 50f),
                PuzzleWallSpec(54f, 0f, 54f, 24f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(45f, 49f, 74f, 33f)
            )
        ),

        // Levels 6-10: Multiplier Gates, Red Hazard Zones, Inverted/Cross Gravity
        PuzzleLevelDefinition(
            levelNumber = 6,
            title = "Molten Floor",
            subtitle = "Avoid the red hazard pit below",
            emitterX = 24f, emitterY = 86f,
            emitterVelX = 0f, emitterVelY = -4f,
            totalParticlesToSpawn = 120,
            goalX = 64f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 98f,
            hazardZones = listOf(
                PuzzleHazardSpec(16f, 4f, 42f, 14f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(16f, 66f, 72f, 34f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 7,
            title = "Doubler Gate",
            subtitle = "Route stream through the 2x cyan gate",
            emitterX = 22f, emitterY = 86f,
            emitterVelX = 0f, emitterVelY = -4f,
            totalParticlesToSpawn = 90,
            goalX = 64f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 105f,
            hazardZones = listOf(
                PuzzleHazardSpec(36f, 4f, 22f, 12f)
            ),
            multiplierGates = listOf(
                PuzzleMultiplierGateSpec(46f, 44f, 54f, 60f, factor = 2)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(16f, 66f, 50f, 46f),
                PuzzleWallSpec(52f, 40f, 74f, 30f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 8,
            title = "Anti-Gravity Updraft",
            subtitle = "Inverted gravity! Catch particles in the sky cup",
            emitterX = 24f, emitterY = 14f,
            emitterVelX = 0f, emitterVelY = 5f,
            totalParticlesToSpawn = 120,
            gravityX = 0f, gravityY = 20f,
            goalX = 64f, goalY = 72f, goalWidth = 24f, goalHeight = 16f,
            invertedCup = true,
            maxInkLength = 98f,
            hazardZones = listOf(
                PuzzleHazardSpec(28f, 86f, 26f, 10f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(16f, 36f, 72f, 66f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 9,
            title = "Crosswind Drift",
            subtitle = "Compensate for rightward wind over hazard",
            emitterX = 22f, emitterY = 86f,
            emitterVelX = 0f, emitterVelY = -4f,
            totalParticlesToSpawn = 120,
            gravityX = 7.5f, gravityY = -20f,
            goalX = 66f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 82f,
            hazardZones = listOf(
                PuzzleHazardSpec(34f, 32f, 20f, 12f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(14f, 64f, 56f, 56f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 10,
            title = "Gauntlet Split",
            subtitle = "Bypass twin hazards & double the flow",
            emitterX = 52f, emitterY = 88f,
            emitterVelX = -2f, emitterVelY = -4f,
            totalParticlesToSpawn = 100,
            goalX = 14f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 88f,
            hazardZones = listOf(
                PuzzleHazardSpec(42f, 16f, 18f, 12f),
                PuzzleHazardSpec(68f, 42f, 20f, 12f)
            ),
            multiplierGates = listOf(
                PuzzleMultiplierGateSpec(32f, 44f, 42f, 58f, factor = 2)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(60f, 68f, 22f, 34f)
            )
        ),

        // Levels 11-15: Fixed Portals, Rotating Bars, Strict 3-Star Ink Efficiency
        PuzzleLevelDefinition(
            levelNumber = 11,
            title = "Quantum Leap",
            subtitle = "Use Portal A to cross the sealed wall",
            emitterX = 24f, emitterY = 86f,
            emitterVelX = 0f, emitterVelY = -4f,
            totalParticlesToSpawn = 120,
            goalX = 62f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 54f,
            twoStarMinRemainingFraction = 0.20f,
            threeStarMinRemainingFraction = 0.42f,
            staticWalls = listOf(
                PuzzleWallSpec(50f, 0f, 50f, 96f)
            ),
            portals = listOf(
                PuzzlePortalSpec(ax = 35f, ay = 40f, bx = 74f, by = 72f, radius = 5.5f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(18f, 62f, 34f, 46f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 12,
            title = "Spinning Mill",
            subtitle = "Catch particles scattered by the rotor",
            emitterX = 50f, emitterY = 88f,
            emitterVelX = 0f, emitterVelY = -5f,
            totalParticlesToSpawn = 130,
            goalX = 66f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 78f,
            twoStarMinRemainingFraction = 0.18f,
            threeStarMinRemainingFraction = 0.38f,
            hazardZones = listOf(
                PuzzleHazardSpec(36f, 4f, 22f, 10f)
            ),
            rotatingBars = listOf(
                PuzzleRotatingBarSpec(centerX = 50f, centerY = 60f, halfLength = 12f, angularSpeed = 1.6f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(32f, 44f, 76f, 31f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 13,
            title = "Portal Carousel",
            subtitle = "Warp into the right-hand rotor zone",
            emitterX = 76f, emitterY = 86f,
            emitterVelX = 0f, emitterVelY = -4f,
            totalParticlesToSpawn = 120,
            goalX = 14f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 60f,
            twoStarMinRemainingFraction = 0.20f,
            threeStarMinRemainingFraction = 0.42f,
            staticWalls = listOf(
                PuzzleWallSpec(50f, 22f, 50f, 92f)
            ),
            hazardZones = listOf(
                PuzzleHazardSpec(42f, 4f, 20f, 10f)
            ),
            portals = listOf(
                PuzzlePortalSpec(ax = 66f, ay = 46f, bx = 26f, by = 76f, radius = 5.5f)
            ),
            rotatingBars = listOf(
                PuzzleRotatingBarSpec(centerX = 26f, centerY = 54f, halfLength = 9f, angularSpeed = 1.3f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(82f, 64f, 66f, 50f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 14,
            title = "Precision Razor",
            subtitle = "Tight ink budget in leftward crosswind",
            emitterX = 76f, emitterY = 86f,
            emitterVelX = 0f, emitterVelY = -4f,
            totalParticlesToSpawn = 110,
            gravityX = -7.0f, gravityY = -22f,
            goalX = 14f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 74f,
            twoStarMinRemainingFraction = 0.16f,
            threeStarMinRemainingFraction = 0.28f,
            hazardZones = listOf(
                PuzzleHazardSpec(44f, 4f, 20f, 12f),
                PuzzleHazardSpec(14f, 52f, 16f, 12f)
            ),
            multiplierGates = listOf(
                PuzzleMultiplierGateSpec(48f, 48f, 56f, 62f, factor = 2)
            ),
            rotatingBars = listOf(
                PuzzleRotatingBarSpec(centerX = 56f, centerY = 36f, halfLength = 9f, angularSpeed = -1.5f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(82f, 68f, 34f, 36f)
            )
        ),
        PuzzleLevelDefinition(
            levelNumber = 15,
            title = "Grand Finale",
            subtitle = "Portal, Multiplier, Rotor & Tight Ink Limit",
            emitterX = 22f, emitterY = 86f,
            emitterVelX = 0f, emitterVelY = -4f,
            totalParticlesToSpawn = 100,
            goalX = 62f, goalY = 12f, goalWidth = 24f, goalHeight = 16f,
            maxInkLength = 62f,
            twoStarMinRemainingFraction = 0.22f,
            threeStarMinRemainingFraction = 0.35f,
            staticWalls = listOf(
                PuzzleWallSpec(50f, 0f, 50f, 94f)
            ),
            hazardZones = listOf(
                PuzzleHazardSpec(22f, 4f, 20f, 10f)
            ),
            portals = listOf(
                PuzzlePortalSpec(ax = 39f, ay = 36f, bx = 74f, by = 78f, radius = 5.5f)
            ),
            multiplierGates = listOf(
                PuzzleMultiplierGateSpec(64f, 56f, 84f, 56f, factor = 2)
            ),
            rotatingBars = listOf(
                PuzzleRotatingBarSpec(centerX = 74f, centerY = 42f, halfLength = 9f, angularSpeed = 1.4f)
            ),
            hintSegments = listOf(
                PuzzleWallSpec(16f, 64f, 38f, 42f)
            )
        )
    )

    fun getLevel(levelNumber: Int): PuzzleLevelDefinition {
        val index = (levelNumber - 1).coerceIn(0, levels.lastIndex)
        return levels[index]
    }
}
