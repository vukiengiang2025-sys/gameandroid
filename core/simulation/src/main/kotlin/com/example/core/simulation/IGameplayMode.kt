package com.example.core.simulation

import com.example.core.physics.ColliderBuffer
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.PhysicsWorld

interface IGameplayMode {
    fun onSetup(world: PhysicsWorld)

    fun onPreStep(world: PhysicsWorld, dt: Float)

    fun onPostStep(world: PhysicsWorld, events: CollisionEventBuffer)

    fun buildColliders(outColliders: ColliderBuffer)
}
