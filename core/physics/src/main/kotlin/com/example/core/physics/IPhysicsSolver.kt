package com.example.core.physics

interface IPhysicsSolver {
    fun init(data: ParticleData, worldWidth: Float, worldHeight: Float)

    fun step(
        frameDeltaTime: Float,
        params: SimulationParams,
        colliders: ColliderBuffer,
        outEvents: CollisionEventBuffer
    ): PhysicsMetrics

    fun interpolateRenderState(alpha: Float, data: ParticleData)

    fun exportSnapshot(
        data: ParticleData,
        colliders: ColliderBuffer,
        outSnapshot: StateSnapshot
    )

    fun restoreSnapshot(
        inSnapshot: StateSnapshot,
        outData: ParticleData,
        outColliders: ColliderBuffer
    )
}
