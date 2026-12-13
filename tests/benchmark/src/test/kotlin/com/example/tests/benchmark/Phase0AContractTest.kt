package com.example.tests.benchmark

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.SimulationParams
import com.example.core.physics.StateSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase0AContractTest {

    @Test
    fun `particleData enforces two-tier allocation and freeIndices reuse`() {
        val data = ParticleData(
            maxParticles = 16,
            typeCount = 4,
            gridWidth = 8,
            gridHeight = 8,
            enableSweptCollision = false,
            enableSpawnGeneration = false,
            enableLife = false
        )

        // Tier 2 extensions remain null unless requested
        assertNull(data.prevPosX)
        assertNull(data.prevPosY)
        assertNull(data.spawnGeneration)
        assertNull(data.life)

        data.enableLifeExtension()
        assertNotNull(data.life)

        val i0 = data.allocateParticle()
        val i1 = data.allocateParticle()
        val i2 = data.allocateParticle()
        assertEquals(0, i0)
        assertEquals(1, i1)
        assertEquals(2, i2)
        assertEquals(3, data.activeCount)

        // Free middle particle and verify freeIndices LIFO reuse
        assertTrue(data.freeParticle(i1))
        assertEquals(2, data.activeCount)
        assertEquals(1, data.freeCount)

        val reused = data.allocateParticle()
        assertEquals(i1, reused)
        assertEquals(3, data.activeCount)
        assertEquals(0, data.freeCount)
    }

    @Test
    fun `particleData checks type index bounds and falls back to zero`() {
        val data = ParticleData(maxParticles = 8, typeCount = 2)
        data.setTypeProperties(typeIndex = 0, invMass = 0.5f, restitution = 0.9f, friction = 0.05f, collisionMask = 1)
        data.setTypeProperties(typeIndex = 1, invMass = 1.0f, restitution = 0.2f, friction = 0.4f, collisionMask = 2)

        assertEquals(0.5f, data.getTypeInvMass(99), 1e-6f)
        assertEquals(0.9f, data.getTypeRestitution(-1), 1e-6f)
        assertEquals(2L, data.typeIndexFallbackCount)
        assertEquals(-1, data.lastInvalidTypeIndex)
    }

    @Test
    fun `physicsWorld enforces 120Hz fixed timestep and slowdown policy`() {
        val world = PhysicsWorld(maxParticles = 32, typeCount = 2, maxColliders = 16)
        val params = SimulationParams()

        // 60 FPS -> 2 substeps, no slowdown
        val metrics60 = world.stepFrame(1f / 60f, params)
        assertEquals(2, metrics60.substepsExecuted)
        assertFalse(metrics60.isSimulationSlowdown)
        assertEquals(0f, metrics60.droppedSimulationTime, 1e-6f)

        // 30 FPS -> capped at 3 substeps, 1 substep dropped, slowdown flagged
        val metrics30 = world.stepFrame(1f / 30f, params)
        assertEquals(3, metrics30.substepsExecuted)
        assertTrue(metrics30.isSimulationSlowdown)
        assertTrue(metrics30.droppedSimulationTime > 0f)

        // RenderSnapshot points directly to ParticleData arrays (zero copy)
        val snapshot = world.getRenderSnapshot()
        assertSame(world.particleData.renderPosX, snapshot.renderPosX)
        assertSame(world.particleData.renderPosY, snapshot.renderPosY)
        assertSame(world.particleData.colorPacked, snapshot.colorPacked)
    }

    @Test
    fun `physicsWorld exports and restores exact state snapshot`() {
        val world = PhysicsWorld(maxParticles = 16, typeCount = 2, maxColliders = 8)
        val p = world.particleData.allocateParticle()
        world.particleData.posX[p] = 12.5f
        world.particleData.posY[p] = 45.25f
        world.particleData.colorPacked[p] = 0xFF00FFFF.toInt()
        world.colliders.addCollider(ColliderBuffer.TYPE_LINE, 0f, 0f, 100f, 0f, priorityBoundary = true)

        val snapshot = StateSnapshot(maxParticles = 16, typeCount = 2, maxColliders = 8)
        world.exportSnapshot(snapshot)

        world.reset()
        assertEquals(0, world.particleData.activeCount)
        assertEquals(0, world.colliders.count)

        world.restoreSnapshot(snapshot)
        assertEquals(1, world.particleData.activeCount)
        assertEquals(12.5f, world.particleData.posX[p], 1e-6f)
        assertEquals(45.25f, world.particleData.posY[p], 1e-6f)
        assertEquals(0xFF00FFFF.toInt(), world.particleData.colorPacked[p])
        assertEquals(1, world.colliders.count)
        assertTrue(world.colliders.isPriorityBoundary[0])
    }
}
