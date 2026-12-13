package com.example.core.simulation

import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.PhysicsMetrics
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.SimulationParams

/**
 * Coordinates the active IGameplayMode lifecycle with PhysicsWorld as Single Source of Truth.
 * Reuses PhysicsWorld's 120Hz Fixed Timestep loop without duplicating simulation loops.
 */
class SimulationController(
    val world: PhysicsWorld,
    val destructionSystem: DestructionSystem = DestructionSystem()
) {
    var activeMode: IGameplayMode? = null
        private set

    var simulationParams: SimulationParams = SimulationParams()

    var modeElapsedSec: Float = 0f
        private set

    private val preSubstepHook: (PhysicsWorld, Float) -> Unit = { w, dt ->
        modeElapsedSec += dt
        val mode = activeMode
        if (mode != null) {
            mode.onPreStep(w, dt)
            w.colliders.clear()
            mode.buildColliders(w.colliders)
        }
    }

    private val postSubstepHook: (PhysicsWorld, CollisionEventBuffer) -> Unit = { w, events ->
        activeMode?.onPostStep(w, events)
        destructionSystem.stepVisualLifetimes(w, PhysicsWorld.FIXED_DT)
    }

    fun setMode(mode: IGameplayMode?) {
        world.reset()
        activeMode = mode
        modeElapsedSec = 0f
        if (mode != null) {
            mode.onSetup(world)
            world.colliders.clear()
            mode.buildColliders(world.colliders)
        }
    }

    fun resetMode() {
        setMode(activeMode)
    }

    fun update(frameDeltaTime: Float): PhysicsMetrics {
        return world.stepFrame(
            frameDeltaTime = frameDeltaTime,
            params = simulationParams,
            onPreSubstep = preSubstepHook,
            onPostSubstep = postSubstepHook
        )
    }
}
