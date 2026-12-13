package com.example.tests.benchmark

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.GridPhysicsSolver
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.SimulationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class Phase2PhysicsStabilityBenchmarkTest {

    @Test
    fun `scenario A uniform distribution 10k and 30k particles stability and metrics`() {
        runUniformScenario(particleCount = 10_000, substeps = 120)
        runUniformScenario(particleCount = 30_000, substeps = 120)
    }

    @Test
    fun `scenario B high density compression 30k particles in 1-9th area activates pressure and prevents wall breach`() {
        val count = 30_000
        val solver = GridPhysicsSolver()
        val world = PhysicsWorld(
            maxParticles = count,
            typeCount = 2,
            gridWidth = 128,
            gridHeight = 128,
            maxColliders = 16,
            worldWidth = 100f,
            worldHeight = 100f,
            solver = solver
        )
        val data = world.particleData
        data.setTypeProperties(0, invMass = 1f, restitution = 0.45f, friction = 0.08f, collisionMask = 1)
        data.setTypeProperties(1, invMass = 1f, restitution = 0.45f, friction = 0.08f, collisionMask = 1)

        // 1/9th chamber: [33.333, 66.667] x [0, 33.333]
        val minX = 33.333f
        val maxX = 66.667f
        val minY = 0.0f
        val maxY = 33.333f

        val colliders = world.colliders
        colliders.addCollider(ColliderBuffer.TYPE_LINE, minX, minY, minX, maxY, priorityBoundary = true)
        colliders.addCollider(ColliderBuffer.TYPE_LINE, maxX, minY, maxX, maxY, priorityBoundary = true)
        colliders.addCollider(ColliderBuffer.TYPE_LINE, minX, minY, maxX, minY, priorityBoundary = true)
        colliders.addCollider(ColliderBuffer.TYPE_LINE, minX, maxY, maxX, maxY, priorityBoundary = true)

        val cols = 175
        val rows = (count + cols - 1) / cols
        val spanX = (maxX - minX) - 1.2f
        val spanY = (maxY - minY) - 1.2f
        val activeFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()

        for (i in 0 until count) {
            val idx = data.allocateParticle()
            val c = i % cols
            val r = i / cols
            val px = minX + 0.6f + (c + 0.5f) / cols.toFloat() * spanX
            val py = minY + 0.6f + (r + 0.5f) / rows.toFloat() * spanY
            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = ((i % 7) - 3) * 0.5f
            data.velY[idx] = -2.0f
            data.radius[idx] = 0.16f
            data.particleType[idx] = (i % 2).toByte()
            data.flags[idx] = activeFlag
        }

        val params = SimulationParams(
            gravityX = 0f,
            gravityY = -9.81f,
            fixedDt = PhysicsWorld.FIXED_DT,
            maxSubstepsPerFrame = 3,
            collisionBudgetPerStep = 200_000,
            densityThreshold = 0.85f
        )

        val steps = 120
        val stepTimesMs = FloatArray(steps)
        var maxObservedOverlap = 0f
        var maxObservedPenetration = 0f
        var maxObservedSpeed = 0f
        var peakDensityObserved = 0f

        for (s in 0 until steps) {
            val metrics = world.stepFrame(PhysicsWorld.FIXED_DT, params)
            stepTimesMs[s] = metrics.physicsStepMs
            if (metrics.maxOverlap > maxObservedOverlap) maxObservedOverlap = metrics.maxOverlap
            if (metrics.boundaryPenetration > maxObservedPenetration) {
                maxObservedPenetration = metrics.boundaryPenetration
            }
            if (metrics.maxSpeed > maxObservedSpeed) maxObservedSpeed = metrics.maxSpeed
            if (solver.lastPeakDensity > peakDensityObserved) peakDensityObserved = solver.lastPeakDensity
        }

        assertAllFinite(data)
        assertTrue(
            "Expected DensityPressureField peak density > ${params.densityThreshold}, got $peakDensityObserved",
            peakDensityObserved > params.densityThreshold
        )
        assertTrue(
            "Expected zero wall breach (boundaryPenetration <= 1e-3f), got $maxObservedPenetration",
            maxObservedPenetration <= 1e-3f
        )
        assertTrue(
            "Expected bounded speed without explosion, got $maxObservedSpeed",
            maxObservedSpeed <= 240.1f
        )

        // Verify every particle stayed strictly inside the 1/9th chamber
        for (i in 0 until count) {
            val r = data.radius[i]
            assertTrue(data.posX[i] >= minX + r - 1e-3f)
            assertTrue(data.posX[i] <= maxX - r + 1e-3f)
            assertTrue(data.posY[i] >= minY + r - 1e-3f)
            assertTrue(data.posY[i] <= maxY - r + 1e-3f)
        }

        stepTimesMs.sort()
        val p50 = stepTimesMs[(steps - 1) * 50 / 100]
        val p95 = stepTimesMs[(steps - 1) * 95 / 100]
        val p99 = stepTimesMs[(steps - 1) * 99 / 100]
        println(
            "Phase2 Scenario B (30k 1/9th Compression, samples=$steps): " +
                "P50=${"%.2f".format(p50)}ms, P95=${"%.2f".format(p95)}ms, P99=${"%.2f".format(p99)}ms, " +
                "peakDensity=${"%.2f".format(peakDensityObserved)}, " +
                "maxOverlap=${"%.4f".format(maxObservedOverlap)}, " +
                "boundaryPenetration=${"%.6f".format(maxObservedPenetration)}, " +
                "maxSpeed=${"%.2f".format(maxObservedSpeed)}"
        )
    }

    @Test
    fun `priority boundary colliders remain 100 percent enforced even under tiny collision budget`() {
        val world = PhysicsWorld(
            maxParticles = 64,
            typeCount = 1,
            maxColliders = 8,
            worldWidth = 100f,
            worldHeight = 100f,
            solver = GridPhysicsSolver()
        )
        val data = world.particleData
        data.setTypeProperties(0, invMass = 1f, restitution = 0.8f, friction = 0f, collisionMask = 1)

        // Priority floor line at y = 20f
        world.colliders.addCollider(
            ColliderBuffer.TYPE_LINE,
            0f, 20f, 100f, 20f,
            priorityBoundary = true
        )
        // Obstacle circle & box in world
        world.colliders.addCollider(
            ColliderBuffer.TYPE_CIRCLE,
            50f, 50f, radiusVal = 5f, priorityBoundary = false
        )
        world.colliders.addCollider(
            ColliderBuffer.TYPE_BOX,
            10f, 10f, 18f, 18f, priorityBoundary = false
        )

        val activeFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()
        for (i in 0 until 64) {
            val idx = data.allocateParticle()
            data.posX[idx] = 10f + (i % 16) * 5f
            data.posY[idx] = 22f + (i / 16) * 2f
            data.velY[idx] = -60f
            data.radius[idx] = 0.4f
            data.flags[idx] = activeFlag
        }

        // Tiny collision budget = 1 pair: priority floor must STILL block 100% of particles
        val tinyBudgetParams = SimulationParams(
            gravityY = -20f,
            collisionBudgetPerStep = 1
        )
        repeat(60) {
            val metrics = world.stepFrame(PhysicsWorld.FIXED_DT, tinyBudgetParams)
            assertTrue(metrics.boundaryPenetration <= 1e-4f)
        }

        for (i in 0 until 64) {
            assertTrue(
                "Particle $i breached priority floor y=20f: posY=${data.posY[i]}",
                data.posY[i] >= 20f + data.radius[i] - 1e-3f
            )
        }
    }

    @Test
    fun `non-physical particles are excluded from particle-particle collisions`() {
        val world = PhysicsWorld(
            maxParticles = 4,
            typeCount = 1,
            worldWidth = 100f,
            worldHeight = 100f,
            solver = GridPhysicsSolver()
        )
        val data = world.particleData
        // Overlapping visual-only particles (FLAG_ACTIVE without FLAG_PHYSICAL)
        val a = data.allocateParticle()
        val b = data.allocateParticle()
        data.posX[a] = 50f
        data.posY[a] = 50f
        data.radius[a] = 1.0f
        data.flags[a] = ParticleData.FLAG_ACTIVE

        data.posX[b] = 50.2f
        data.posY[b] = 50f
        data.radius[b] = 1.0f
        data.flags[b] = ParticleData.FLAG_ACTIVE

        val metrics = world.stepFrame(PhysicsWorld.FIXED_DT, SimulationParams(gravityY = 0f))
        assertEquals(0f, metrics.maxOverlap, 1e-6f)
        assertEquals(50f, data.posX[a], 1e-6f)
        assertEquals(50.2f, data.posX[b], 1e-6f)
    }

    private fun runUniformScenario(particleCount: Int, substeps: Int) {
        val world = PhysicsWorld(
            maxParticles = particleCount,
            typeCount = 2,
            gridWidth = 128,
            gridHeight = 128,
            maxColliders = 8,
            worldWidth = 100f,
            worldHeight = 100f,
            solver = GridPhysicsSolver()
        )
        val data = world.particleData
        data.setTypeProperties(0, invMass = 1f, restitution = 0.7f, friction = 0.05f, collisionMask = 1)
        data.setTypeProperties(1, invMass = 0.9f, restitution = 0.75f, friction = 0.04f, collisionMask = 1)

        // Closed priority boundary walls
        val colliders = world.colliders
        colliders.addCollider(ColliderBuffer.TYPE_LINE, 0f, 0f, 0f, 100f, priorityBoundary = true)
        colliders.addCollider(ColliderBuffer.TYPE_LINE, 100f, 0f, 100f, 100f, priorityBoundary = true)
        colliders.addCollider(ColliderBuffer.TYPE_LINE, 0f, 0f, 100f, 0f, priorityBoundary = true)
        colliders.addCollider(ColliderBuffer.TYPE_LINE, 0f, 100f, 100f, 100f, priorityBoundary = true)

        val cols = sqrt(particleCount.toFloat()).toInt().coerceAtLeast(1)
        val rows = (particleCount + cols - 1) / cols
        val activeFlag = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()

        for (i in 0 until particleCount) {
            val idx = data.allocateParticle()
            val c = i % cols
            val r = i / cols
            val px = 2f + (c + 0.5f) / cols.toFloat() * 96f
            val py = 2f + (r + 0.5f) / rows.toFloat() * 96f
            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = ((i % 11) - 5) * 1.2f
            data.velY[idx] = ((i % 5) - 2) * 0.8f
            data.radius[idx] = if (particleCount <= 10_000) 0.28f else 0.20f
            data.particleType[idx] = (i % 2).toByte()
            data.flags[idx] = activeFlag
        }

        val params = SimulationParams(gravityX = 0f, gravityY = -9.81f)
        val stepTimesMs = FloatArray(substeps)
        var maxOverlap = 0f
        var maxPenetration = 0f

        for (s in 0 until substeps) {
            val metrics = world.stepFrame(PhysicsWorld.FIXED_DT, params)
            stepTimesMs[s] = metrics.physicsStepMs
            if (metrics.maxOverlap > maxOverlap) maxOverlap = metrics.maxOverlap
            if (metrics.boundaryPenetration > maxPenetration) maxPenetration = metrics.boundaryPenetration
        }

        assertAllFinite(data)
        assertTrue("Uniform $particleCount boundary breach: $maxPenetration", maxPenetration <= 1e-4f)
        assertTrue("Uniform $particleCount excessive overlap: $maxOverlap", maxOverlap < 0.5f)

        stepTimesMs.sort()
        val p50 = stepTimesMs[(substeps - 1) * 50 / 100]
        val p95 = stepTimesMs[(substeps - 1) * 95 / 100]
        val p99 = stepTimesMs[(substeps - 1) * 99 / 100]
        println(
            "Phase2 Scenario A (Uniform $particleCount, samples=$substeps): " +
                "P50=${"%.2f".format(p50)}ms, P95=${"%.2f".format(p95)}ms, P99=${"%.2f".format(p99)}ms, " +
                "maxOverlap=${"%.4f".format(maxOverlap)}, boundaryPenetration=${"%.6f".format(maxPenetration)}"
        )
    }

    private fun assertAllFinite(data: ParticleData) {
        for (i in 0 until data.highWaterCount) {
            assertFalse("NaN posX at $i", data.posX[i].isNaN())
            assertFalse("NaN posY at $i", data.posY[i].isNaN())
            assertFalse("Infinite velX at $i", data.velX[i].isInfinite())
            assertFalse("Infinite velY at $i", data.velY[i].isInfinite())
        }
    }
}
