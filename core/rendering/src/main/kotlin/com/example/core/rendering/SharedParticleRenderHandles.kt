package com.example.core.rendering

/**
 * Shared OpenGL ES 3.0 buffer and shader program handles published by [InstancedParticleRenderer]
 * on the main GLThread for zero-copy, zero-reload offscreen rendering in a shared EGLContext.
 *
 * Note: In OpenGL ES 3.0, VBOs and Shader Programs are shared across EGLContexts created with
 * `share_context`, while VAOs and FBOs are per-context and must be bound locally by each thread.
 */
class SharedParticleRenderHandles {
    @Volatile var particleProgramId: Int = 0
    @Volatile var quadVboId: Int = 0
    @Volatile var instanceVboId: Int = 0
    @Volatile var particleDrawCount: Int = 0
    @Volatile var instanceStrideBytes: Int = 24
    @Volatile var paletteShaderIndex: Int = 0
    @Volatile var qualityOrdinal: Int = 0

    @Volatile var colliderProgramId: Int = 0
    @Volatile var colliderVboId: Int = 0
    @Volatile var colliderVertexCount: Int = 0
    @Volatile var colliderStrideBytes: Int = 24

    @Volatile var worldWidth: Float = 100f
    @Volatile var worldHeight: Float = 100f
    @Volatile var generationId: Long = 0L
}
