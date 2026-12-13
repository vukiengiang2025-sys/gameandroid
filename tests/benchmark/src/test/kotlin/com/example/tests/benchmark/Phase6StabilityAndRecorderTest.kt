package com.example.tests.benchmark

import com.example.core.physics.AdaptiveQualityGuard
import com.example.core.physics.ColliderBuffer
import com.example.core.physics.GridPhysicsSolver
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.QualityTier
import com.example.core.physics.SimulationParams
import com.example.core.rendering.SharedParticleRenderHandles
import com.example.core.simulation.DestructionSystem
import com.example.features.recorder.VideoResolutionPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase6StabilityAndRecorderTest {

    @Test
    fun adaptiveQualityGuard_stepsDownOnSustainedOverloadAndRecoversWithHysteresis() {
        val guard = AdaptiveQualityGuard()
        assertEquals(QualityTier.HIGH, guard.currentTier)

        // Insufficient sample count (< 30) must not trigger downgrade
        repeat(40) {
            guard.update(p95FrameMs = 28.0f, sampleCount = 10, dtSec = 0.1f)
        }
        assertEquals(QualityTier.HIGH, guard.currentTier)

        // Transient spike (2.0s < 3.0s) followed by normal frame clears overload timer
        repeat(20) {
            guard.update(p95FrameMs = 25.0f, sampleCount = 60, dtSec = 0.1f)
        }
        assertEquals(QualityTier.HIGH, guard.currentTier)
        guard.update(p95FrameMs = 18.0f, sampleCount = 60, dtSec = 0.1f)
        assertEquals(0f, guard.overloadAccumSec, 1e-5f)

        // Sustained overload for 3.0s -> HIGH -> MEDIUM
        repeat(30) {
            guard.update(p95FrameMs = 24.5f, sampleCount = 120, dtSec = 0.1f)
        }
        assertEquals(QualityTier.MEDIUM, guard.currentTier)
        assertEquals(1, guard.downgradeCount)

        // Deadband (15.5..22.0 ms) holds tier steady without oscillation
        repeat(60) {
            guard.update(p95FrameMs = 18.5f, sampleCount = 120, dtSec = 0.1f)
        }
        assertEquals(QualityTier.MEDIUM, guard.currentTier)

        // Another 3.0s overload -> MEDIUM -> LOW
        repeat(30) {
            guard.update(p95FrameMs = 26.0f, sampleCount = 120, dtSec = 0.1f)
        }
        assertEquals(QualityTier.LOW, guard.currentTier)
        assertEquals(2, guard.downgradeCount)

        // Sustained recovery <= 15.5ms for 5.0s -> LOW -> MEDIUM -> HIGH
        repeat(50) {
            guard.update(p95FrameMs = 13.0f, sampleCount = 120, dtSec = 0.1f)
        }
        assertEquals(QualityTier.MEDIUM, guard.currentTier)
        assertEquals(1, guard.upgradeCount)

        repeat(50) {
            guard.update(p95FrameMs = 12.5f, sampleCount = 120, dtSec = 0.1f)
        }
        assertEquals(QualityTier.HIGH, guard.currentTier)
        assertEquals(2, guard.upgradeCount)

        // Manual override disables automatic downgrade
        guard.autoQualityEnabled = false
        guard.setManualTier(QualityTier.HIGH)
        repeat(50) {
            guard.update(p95FrameMs = 35.0f, sampleCount = 120, dtSec = 0.1f)
        }
        assertEquals(QualityTier.HIGH, guard.currentTier)
        assertEquals(1f / 120f, PhysicsWorld.FIXED_DT, 1e-7f)
    }

    @Test
    fun longRunStressTest_30MinutesAt120Hz_preservesMemoryAndBoundaryStability() {
        val world = PhysicsWorld(
            maxParticles = 4_000,
            typeCount = 4,
            gridWidth = 64,
            gridHeight = 64,
            maxColliders = 16,
            enableLife = true,
            worldWidth = 100f,
            worldHeight = 100f,
            solver = GridPhysicsSolver()
        )
        val destructionSystem = DestructionSystem()

        // Box boundary colliders
        world.colliders.addCollider(ColliderBuffer.TYPE_LINE, 0f, 0f, 0f, 100f, priorityBoundary = true)
        world.colliders.addCollider(ColliderBuffer.TYPE_LINE, 100f, 0f, 100f, 100f, priorityBoundary = true)
        world.colliders.addCollider(ColliderBuffer.TYPE_LINE, 0f, 0f, 100f, 0f, priorityBoundary = true)
        world.colliders.addCollider(ColliderBuffer.TYPE_LINE, 0f, 100f, 100f, 100f, priorityBoundary = true)

        val data = world.particleData
        data.setTypeProperties(0, invMass = 1.0f, restitution = 0.78f, friction = 0.03f, collisionMask = 1)
        val physFlags = (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()

        // Seed 350 colliding physical particles
        for (i in 0 until 350) {
            val idx = data.allocateParticle()
            assertTrue(idx >= 0)
            val col = i % 20
            val row = i / 20
            val px = 8f + col * 4.2f
            val py = 12f + row * 4.2f
            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = ((i % 9) - 4) * 2.5f
            data.velY[idx] = ((i % 7) - 3) * 2.0f
            data.radius[idx] = 0.55f
            data.colorPacked[idx] = 0xFF00E5FF.toInt()
            data.particleType[idx] = 0
            data.flags[idx] = physFlags
        }

        val params = SimulationParams(
            gravityX = 0f,
            gravityY = -18f,
            fixedDt = PhysicsWorld.FIXED_DT,
            maxSubstepsPerFrame = 3,
            maxAccumulator = 0.05f,
            collisionBudgetPerStep = 40_000,
            densityThreshold = 0.85f
        )

        // 30 minutes at 120Hz = 1800s * 120 = 216,000 substeps (72,000 frames @ 3 substeps/frame)
        val totalFrames = 72_000
        val frameDt = PhysicsWorld.FIXED_DT * 3f
        var maxObservedBoundaryPen = 0f

        for (frame in 0 until totalFrames) {
            // Periodic visual burst spawn/expire cycles to stress free-list recycling
            if (frame % 60 == 0 && data.activeCount < 3_500) {
                destructionSystem.triggerRadialBurst(
                    world = world,
                    originX = 50f,
                    originY = 65f,
                    sparkCount = 12,
                    baseSpeed = 16f,
                    sparkRadius = 0.32f,
                    lifeSec = 0.35f
                )
            }
            destructionSystem.stepVisualLifetimes(world, frameDt)

            val metrics = world.stepFrame(frameDt, params)
            assertFalse("Slowdown should not occur under fixed 3-substep load", metrics.isSimulationSlowdown)
            if (metrics.boundaryPenetration > maxObservedBoundaryPen) {
                maxObservedBoundaryPen = metrics.boundaryPenetration
            }

            // Periodic non-compacted free + reuse + compact accounting check
            if (frame % 3_600 == 0) {
                if (data.activeCount > 10) {
                    data.freeParticle(data.highWaterCount - 1)
                }
                assertEquals(
                    "Active + Free must equal highWaterCount before compact",
                    data.highWaterCount,
                    data.activeCount + data.freeCount
                )
                data.compact()
                assertEquals(0, data.freeCount)
                assertEquals(data.activeCount, data.highWaterCount)
            }
        }

        assertEquals(216_000L, world.totalSubstepsExecuted)
        assertEquals(0.0, world.totalDroppedSimulationTime, 1e-6)
        assertEquals(0L, data.typeIndexFallbackCount)
        assertEquals(data.highWaterCount, data.activeCount + data.freeCount)

        // Verify zero NaN / Inf state after 30 simulated minutes
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        for (i in 0 until data.highWaterCount) {
            if ((data.flags[i].toInt() and activeBit) == 0) continue
            assertTrue("posX[$i] finite", data.posX[i].isFinite())
            assertTrue("posY[$i] finite", data.posY[i].isFinite())
            assertTrue("velX[$i] finite", data.velX[i].isFinite())
            assertTrue("velY[$i] finite", data.velY[i].isFinite())
            assertTrue("renderPosX[$i] finite", data.renderPosX[i].isFinite())
            assertTrue("renderPosY[$i] finite", data.renderPosY[i].isFinite())
        }

        assertTrue(
            "Boundary penetration ($maxObservedBoundaryPen) exceeded safe bound",
            maxObservedBoundaryPen <= 0.15f
        )
    }

    @Test
    fun videoPresetsAndSharedHandles_matchNineSixteenContracts() {
        assertEquals(720, VideoResolutionPreset.HD_720P.width)
        assertEquals(1280, VideoResolutionPreset.HD_720P.height)
        assertEquals(1080, VideoResolutionPreset.FHD_1080P.width)
        assertEquals(1920, VideoResolutionPreset.FHD_1080P.height)
        assertEquals(9f / 16f, VideoResolutionPreset.HD_720P.width.toFloat() / VideoResolutionPreset.HD_720P.height, 1e-5f)
        assertEquals(9f / 16f, VideoResolutionPreset.FHD_1080P.width.toFloat() / VideoResolutionPreset.FHD_1080P.height, 1e-5f)

        val handles = SharedParticleRenderHandles()
        assertEquals(24, handles.instanceStrideBytes)
        assertEquals(24, handles.colliderStrideBytes)
        assertEquals(0L, handles.generationId)
    }
}
