package com.example.tests.benchmark

import com.example.core.physics.GridPhysicsSolver
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.SimulationParams
import com.example.core.simulation.DestructionSystem
import com.example.core.simulation.SimulationController
import com.example.features.hydraulic.HydraulicPressMode
import com.example.features.iris.IrisApertureMode
import com.example.features.sweeping.SweepingMultiplierMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4GameplayModesTest {

    @Test
    fun `switching between all three gameplay modes never leaks particles or exceeds maxParticles`() {
        val maxParticles = 30_000
        val world = PhysicsWorld(
            maxParticles = maxParticles,
            typeCount = 4,
            gridWidth = 128,
            gridHeight = 128,
            maxColliders = 64,
            worldWidth = 100f,
            worldHeight = 100f,
            solver = GridPhysicsSolver()
        )
        val destruction = DestructionSystem()
        val controller = SimulationController(world, destruction).apply {
            simulationParams = SimulationParams(gravityY = -22f)
        }

        val iris = IrisApertureMode(
            initialParticles = 300,
            maxPhysicalParticles = 600,
            maxTotalParticles = 5_000,
            destructionSystem = destruction
        )
        val sweeping = SweepingMultiplierMode(
            initialParticles = 120,
            destructionThreshold = 25_000,
            maxPhysicalParticles = 12_000,
            destructionSystem = destruction
        )
        val hydraulic = HydraulicPressMode(
            particleCount = 1_500,
            pressSpeed = 8f,
            destructionSystem = destruction
        )

        repeat(2) {
            controller.setMode(iris)
            assertEquals(300, world.particleData.activeCount)
            repeat(90) {
                controller.update(1f / 60f)
                assertTrue(world.particleData.activeCount <= maxParticles)
                assertTrue(world.particleData.highWaterCount <= maxParticles)
            }

            controller.setMode(sweeping)
            assertEquals(120, world.particleData.activeCount)
            repeat(60) {
                controller.update(1f / 60f)
                assertTrue(world.particleData.activeCount <= maxParticles)
                assertTrue(world.particleData.highWaterCount <= maxParticles)
            }

            controller.setMode(hydraulic)
            assertEquals(1_500, world.particleData.activeCount)
            repeat(60) {
                controller.update(1f / 60f)
                assertTrue(world.particleData.activeCount <= maxParticles)
                assertTrue(world.particleData.highWaterCount <= maxParticles)
            }
        }

        // Verify resetMode restores exact initial particle count cleanly
        controller.resetMode()
        assertEquals(1_500, world.particleData.activeCount)
        assertFalse(hydraulic.isExploded)
    }

    @Test
    fun `iris mode caps physical particles and converts overflow spawns to visual particles`() {
        val world = PhysicsWorld(
            maxParticles = 4_000,
            typeCount = 4,
            maxColliders = 64,
            solver = GridPhysicsSolver()
        )
        val controller = SimulationController(world).apply {
            simulationParams = SimulationParams(gravityY = 0f)
        }
        val iris = IrisApertureMode(
            initialParticles = 240,
            maxPhysicalParticles = 320,
            maxTotalParticles = 2_000
        )
        controller.setMode(iris)

        // Place initial particles near center so core duplication fires rapidly
        val data = world.particleData
        for (i in 0 until data.activeCount) {
            data.posX[i] = 50f + ((i % 9) - 4) * 1.1f
            data.posY[i] = 50f + ((i / 9 % 9) - 4) * 1.1f
            data.renderPosX[i] = data.posX[i]
            data.renderPosY[i] = data.posY[i]
        }

        repeat(240) {
            controller.update(1f / 60f)
        }

        assertTrue("Expected duplications in Iris mode", iris.totalDuplications > 0)
        assertTrue("Expected total activeCount > physical cap", data.activeCount > 320)

        val physicalRequired = ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()
        var actualPhysical = 0
        for (i in 0 until data.highWaterCount) {
            if ((data.flags[i].toInt() and physicalRequired) == physicalRequired) {
                actualPhysical++
            }
        }
        assertTrue(
            "Physical count ($actualPhysical) must remain capped near maxPhysicalParticles (320)",
            actualPhysical <= 320
        )
    }

    @Test
    fun `sweeping multiplier mode multiplies up to 25k threshold and shatters chamber walls`() {
        val world = PhysicsWorld(
            maxParticles = 30_000,
            typeCount = 4,
            gridWidth = 128,
            gridHeight = 128,
            maxColliders = 32,
            solver = GridPhysicsSolver()
        )
        val controller = SimulationController(world).apply {
            simulationParams = SimulationParams(gravityY = -28f)
        }
        val sweeping = SweepingMultiplierMode(
            initialParticles = 600,
            destructionThreshold = 25_000,
            maxPhysicalParticles = 8_000
        )
        controller.setMode(sweeping)
        assertFalse(sweeping.isDestroyed)
        assertTrue(world.colliders.count > 0)

        var steps = 0
        while (!sweeping.isDestroyed && steps < 900) {
            controller.update(1f / 60f)
            steps++
        }

        assertTrue(
            "SweepingMultiplierMode should reach 25,000 threshold and destroy walls (active=${world.particleData.activeCount})",
            sweeping.isDestroyed
        )
        assertTrue(
            "Active count at destruction should be >= 25,000, was ${world.particleData.activeCount}",
            world.particleData.activeCount >= 25_000
        )
        assertTrue(
            "Active count must never exceed maxParticles (30,000)",
            world.particleData.activeCount <= 30_000
        )
        // After destruction, chamber colliders are removed
        assertEquals(0, world.colliders.count)
    }

    @Test
    fun `hydraulic press compresses particles without piston breach and explodes at critical pressure`() {
        val world = PhysicsWorld(
            maxParticles = 10_000,
            typeCount = 4,
            gridWidth = 128,
            gridHeight = 128,
            maxColliders = 64,
            solver = GridPhysicsSolver()
        )
        val controller = SimulationController(world).apply {
            simulationParams = SimulationParams(gravityY = 0f)
        }
        val hydraulic = HydraulicPressMode(
            particleCount = 3_500,
            pressSpeed = 9.0f,
            minPistonGap = 11.0f,
            criticalPressureThreshold = 0.95f
        )
        controller.setMode(hydraulic)

        var maxPenetrationBeforeExplosion = 0f
        var explodedAtStep = -1

        for (step in 0 until 360) {
            val wasExploded = hydraulic.isExploded
            val metrics = controller.update(1f / 60f)
            if (!wasExploded && !hydraulic.isExploded) {
                if (metrics.boundaryPenetration > maxPenetrationBeforeExplosion) {
                    maxPenetrationBeforeExplosion = metrics.boundaryPenetration
                }
            }
            if (!wasExploded && hydraulic.isExploded) {
                explodedAtStep = step
                break
            }
        }

        assertTrue("HydraulicPressMode should reach critical pressure and explode", hydraulic.isExploded)
        assertTrue("Explosion should happen within simulation steps", explodedAtStep >= 0)
        assertTrue(
            "Particles must not penetrate priority pistons (boundaryPenetration=$maxPenetrationBeforeExplosion)",
            maxPenetrationBeforeExplosion <= 1e-3f
        )
        // Pistons & ring removed after explosion, burst visual sparks added
        assertEquals(0, world.colliders.count)
        assertTrue(world.particleData.activeCount > 3_500)
    }
}
