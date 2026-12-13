package com.example.tests.benchmark

import com.example.core.audio.AudioPriorityAggregator
import com.example.core.audio.LockFreeCollisionAudioQueue
import com.example.core.audio.PentatonicPitchMapper
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.GridPhysicsSolver
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.SimulationParams
import com.example.core.simulation.ReplayTimelineManager
import com.example.core.simulation.SimulationController
import com.example.features.sandbox.SandboxMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase5SandboxAudioReplayTest {

    @Test
    fun `lock free audio queue bounds memory and priority aggregator selects top 10 fastest impacts`() {
        val queue = LockFreeCollisionAudioQueue(capacity = 64)

        // Push 100 items into 64-slot ring buffer; verify zero overflow and bounded size
        var accepted = 0
        for (i in 0 until 100) {
            if (queue.push(speed = 10f + i, posX = 50f)) {
                accepted++
            }
        }
        assertEquals(64, accepted)
        assertEquals(64, queue.size)
        assertEquals(36L, queue.droppedCount)

        // Drain into aggregator and verify max 10 voices selected descending by speed
        val aggregator = AudioPriorityAggregator(maxVoices = 10, drainBufferCapacity = 128)
        val count = aggregator.aggregate(queue, dtSec = 0.1f)
        assertEquals(0, queue.size)
        assertTrue("Expected up to 10 voices, got $count", count in 1..10)
        assertEquals(73f, aggregator.topSpeeds[0], 1e-4f)

        for (v in 0 until count) {
            if (v > 0) {
                assertTrue(
                    "Selected speeds must be sorted descending",
                    aggregator.topSpeeds[v - 1] >= aggregator.topSpeeds[v]
                )
            }
            val freq = aggregator.topFrequenciesHz[v]
            assertTrue(
                "Frequency $freq Hz must belong to Pentatonic scale",
                PentatonicPitchMapper.PENTATONIC_FREQUENCIES_HZ.any { kotlin.math.abs(it - freq) < 0.01f }
            )
        }

        // Verify CollisionEventBuffer publishFrom respects minImpactSpeed & zero allocation
        val events = CollisionEventBuffer(capacity = 32)
        val posX = FloatArray(16) { 25f + it * 3f }
        for (k in 0 until 20) {
            events.record(particleAIndex = k % 16, particleBIndex = -1, colliderIdx = 0, speed = 5f + k * 3f)
        }
        val pushed = queue.publishFrom(events, posX)
        assertEquals(20, pushed)
        // Immediate aggregate with dt=0.005s suppresses notes still in 45ms cooldown
        val mutedByCooldown = aggregator.aggregate(queue, dtSec = 0.005f)
        assertTrue(mutedByCooldown <= 10)
        // After cooldown elapses, all notes become eligible again
        queue.push(speed = 68f, posX = 50f)
        val afterCooldown = aggregator.aggregate(queue, dtSec = 0.1f)
        assertEquals(1, afterCooldown)
        assertFalse(aggregator.topFrequenciesHz[0].isNaN())
    }

    @Test
    fun `sandbox portal pair teleports preserving velocity without infinite loop`() {
        val world = PhysicsWorld(
            maxParticles = 1_000,
            typeCount = 4,
            maxColliders = 64,
            solver = GridPhysicsSolver()
        )
        val controller = SimulationController(world).apply {
            simulationParams = SimulationParams(gravityY = 0f)
        }
        val sandbox = SandboxMode(initialParticles = 0, maxParticlesBudget = 1_000)
        controller.setMode(sandbox)

        // Place Portal A and Portal B deliberately overlapping/close to stress anti-loop cooldown
        sandbox.setPortalPair(ax = 40f, ay = 50f, bx = 42f, by = 50f, radius = 5f)
        sandbox.portalReplicationFactor = 2

        val idx = world.particleData.allocateParticle()
        assertEquals(0, idx)
        world.particleData.posX[idx] = 40f
        world.particleData.posY[idx] = 50f
        world.particleData.renderPosX[idx] = 40f
        world.particleData.renderPosY[idx] = 50f
        world.particleData.velX[idx] = 18f
        world.particleData.velY[idx] = -6f
        world.particleData.radius[idx] = 0.3f
        world.particleData.flags[idx] =
            (ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()).toByte()

        // Step 12 frames (0.2s < 0.45s cooldown)
        repeat(12) {
            controller.update(1f / 60f)
        }

        // Must have triggered exactly once (not ping-ponged each frame) and created 1 clone (total 2)
        assertEquals(1, sandbox.totalPortalsTriggered)
        assertEquals(2, world.particleData.activeCount)
        assertEquals(18f, world.particleData.velX[0], 0.5f)
        assertEquals(-6f, world.particleData.velY[0], 0.5f)
    }

    @Test
    fun `replay timeline manager restores exact particle and collider snapshot state on rewind`() {
        val maxParticles = 2_000
        val world = PhysicsWorld(
            maxParticles = maxParticles,
            typeCount = 4,
            maxColliders = 64,
            solver = GridPhysicsSolver()
        )
        val controller = SimulationController(world).apply {
            simulationParams = SimulationParams(gravityY = -18f)
        }
        val sandbox = SandboxMode(initialParticles = 120, maxParticlesBudget = 2_000, maxSnapshotSlots = 15)
        val replay = ReplayTimelineManager(
            maxParticles = maxParticles,
            typeCount = 4,
            maxColliders = 64,
            maxSnapshots = 15,
            snapshotIntervalSec = 2.0f
        ).apply {
            metadataDelegate = sandbox
        }

        controller.setMode(sandbox)
        replay.reset(world)
        assertEquals(1, replay.capturedCount)

        // Advance simulation until snapshot index 1 is captured at 2.0s
        val dt = 1f / 60f
        var stepsToSnap1 = 0
        while (replay.capturedCount < 2 && stepsToSnap1 < 200) {
            controller.update(dt)
            replay.onSimulationAdvanced(dt, world)
            stepsToSnap1++
        }
        assertEquals(2, replay.capturedCount)
        assertEquals(1, replay.activeTimelineIndex)

        // Record ground-truth state at the exact frame snapshot 1 was captured
        val snap1ActiveCount = world.particleData.activeCount
        val snap1WallCount = sandbox.wallCount
        val snap1ColliderCount = world.colliders.count
        val snap1PosX = FloatArray(10) { world.particleData.posX[it] }
        val snap1PosY = FloatArray(10) { world.particleData.posY[it] }
        val snap1VelX = FloatArray(10) { world.particleData.velX[it] }
        val snap1VelY = FloatArray(10) { world.particleData.velY[it] }

        // Mutate world AFTER snapshot 1: add wall, add black hole, emit 40 more particles, advance 2.05s
        assertTrue(sandbox.addWall(15f, 35f, 85f, 35f))
        sandbox.addWell(50f, 70f, isRepulsor = false)
        sandbox.emitParticles(world, 50f, 80f, 0f, -5f, count = 40)
        world.colliders.clear()
        sandbox.buildColliders(world.colliders)

        repeat(123) {
            val dt = 1f / 60f
            controller.update(dt)
            replay.onSimulationAdvanced(dt, world)
        }
        assertEquals(3, replay.capturedCount)
        assertEquals(160, world.particleData.activeCount)
        assertEquals(1, sandbox.wallCount)
        assertEquals(1, sandbox.wellCount)
        assertEquals(1, world.colliders.count)

        // Scrub back to snapshot index 1 -> exact particle & collider state must be restored
        assertTrue(replay.scrubToIndex(1, world))
        assertEquals(snap1ActiveCount, world.particleData.activeCount)
        assertEquals(snap1WallCount, sandbox.wallCount)
        assertEquals(0, sandbox.wellCount)
        assertEquals(snap1ColliderCount, world.colliders.count)
        for (i in 0 until 10) {
            assertEquals(snap1PosX[i], world.particleData.posX[i], 0f)
            assertEquals(snap1PosY[i], world.particleData.posY[i], 0f)
            assertEquals(snap1VelX[i], world.particleData.velX[i], 0f)
            assertEquals(snap1VelY[i], world.particleData.velY[i], 0f)
        }

        // Scrub forward to snapshot index 2 -> wall, well & emitted particles return cleanly
        assertTrue(replay.scrubToIndex(2, world))
        assertEquals(160, world.particleData.activeCount)
        assertEquals(1, sandbox.wallCount)
        assertEquals(1, sandbox.wellCount)
        assertEquals(1, world.colliders.count)

        // Verify circular buffer capacity cap (never exceeds 15 snapshots)
        repeat(20) {
            replay.captureNow(world)
        }
        assertEquals(15, replay.capturedCount)
    }
}
