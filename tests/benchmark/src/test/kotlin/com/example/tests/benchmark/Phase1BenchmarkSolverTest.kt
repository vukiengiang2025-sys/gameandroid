package com.example.tests.benchmark

import com.example.core.physics.BenchmarkMotionSolver
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.SimulationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1BenchmarkSolverTest {

    @Test
    fun `benchmarkMotionSolver integrates gravity and bounces cleanly off rectangular bounds`() {
        val world = PhysicsWorld(
            maxParticles = 10,
            typeCount = 1,
            worldWidth = 100f,
            worldHeight = 100f,
            solver = BenchmarkMotionSolver()
        )
        val data = world.particleData
        data.setTypeProperties(0, invMass = 1f, restitution = 0.8f, friction = 0f, collisionMask = 1)

        val p = data.allocateParticle()
        data.posX[p] = 2.0f
        data.posY[p] = 1.1f
        data.velX[p] = 0f
        data.velY[p] = -30f
        data.radius[p] = 1.0f
        data.particleType[p] = 0
        data.flags[p] = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()

        val params = SimulationParams(gravityX = 0f, gravityY = -10f)
        // Step 1 frame at 60Hz -> 2 fixed substeps of 1/120s
        val metrics = world.stepFrame(1f / 60f, params)

        assertEquals(2, metrics.substepsExecuted)
        // Particle must stay clamped within [radius, worldHeight - radius] and bounce upward
        assertTrue(data.posY[p] >= data.radius[p])
        assertTrue(data.velY[p] > 0f)
        assertEquals(data.posX[p], data.renderPosX[p], 1e-6f)
        assertEquals(data.posY[p], data.renderPosY[p], 1e-6f)
    }
}
