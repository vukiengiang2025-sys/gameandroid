package com.example.core.rendering

import android.opengl.GLES30
import com.example.core.physics.ColliderBuffer
import com.example.core.physics.ParticleData
import com.example.core.physics.QualityTier
import com.example.core.physics.RenderMetrics
import com.example.core.physics.RenderSnapshot
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.min
import kotlin.math.sqrt

/**
 * OpenGL ES 3.0 instanced particle renderer implementing IRenderEngine.
 * Supports:
 * - QualityTier.LOW: Direct screen rendering with simple additive glow (and safe FBO fallback target)
 * - QualityTier.MEDIUM: Half-resolution multi-pass Bloom pipeline
 * - QualityTier.HIGH: Full-resolution multi-pass Bloom + ping-pong motion trails
 * - Dynamic shader ColorPalette mapping & ColliderBuffer visualization
 * Zero heap/buffer allocations inside renderFrame().
 */
class InstancedParticleRenderer(
    private val maxParticles: Int = ParticleData.DEFAULT_MAX_PARTICLES,
    private val worldWidth: Float = 100f,
    private val worldHeight: Float = 100f,
    val frameTimeTracker: FrameTimeTracker = FrameTimeTracker()
) : IRenderEngine {

    init {
        require(maxParticles > 0) { "maxParticles must be positive" }
        require(worldWidth > 0f && worldHeight > 0f) { "world dimensions must be positive" }
    }

    private val shaderManager = ShaderManager()
    private val frameBufferPool = FrameBufferPool()
    private val bloomRenderer = BloomRenderer()
    private val colliderRenderer = ColliderRenderer()

    @Volatile
    var colorPalette: ColorPalette = ColorPalette.NEON_CYAN_MAGENTA

    @Volatile
    var activeColliders: ColliderBuffer? = null

    @Volatile
    var activeGuideOverlay: VisualGuideOverlayBuffer? = null

    val sharedHandles = SharedParticleRenderHandles()

    @Volatile
    var isSharedContextRecordingActive: Boolean = false

    val isUsingFboFallback: Boolean
        get() = frameBufferPool.hasFallbackWarning

    private val vaoIds = IntArray(2)
    private val vboIds = IntArray(3) // [0] = quad corners, [1..2] = ping-pong per-instance buffers
    private var instanceWriteSlot: Int = 0
    private var lastCommittedInstanceVboId: Int = 0

    // Preallocated staging buffers (24 bytes / 6 ints per instance)
    private val stagingInts = IntArray(maxParticles * INTS_PER_INSTANCE)
    private val instanceByteBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(maxParticles * STRIDE_BYTES)
        .order(ByteOrder.nativeOrder())
    private val instanceIntBuffer = instanceByteBuffer.asIntBuffer()

    // Motion history buffers for VELOCITY_HEATMAP palette without touching ParticleData
    private val prevRenderX = FloatArray(maxParticles)
    private val prevRenderY = FloatArray(maxParticles)
    private var lastTrackedActiveCount: Int = 0

    private val quadVerticesBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTICES.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTICES)
            position(0)
        }

    // Uniform locations
    private var uWorldCenterLoc: Int = -1
    private var uNdcScaleLoc: Int = -1
    private var uPixelsPerWorldUnitLoc: Int = -1
    private var uQualityModeLoc: Int = -1
    private var uPaletteModeLoc: Int = -1

    // Viewport state
    @Volatile private var viewportWidth: Int = 1
    @Volatile private var viewportHeight: Int = 1
    @Volatile private var scaleToPixels: Float = 1f
    @Volatile private var ndcScaleX: Float = 1f
    @Volatile private var ndcScaleY: Float = 1f

    // GPU disjoint timer query ring
    var isGpuTimingSupported: Boolean = false
        private set
    private val timerQueryIds = IntArray(QUERY_RING_SIZE)
    private val timerQueryPending = BooleanArray(QUERY_RING_SIZE)
    private val queryTempResult = IntArray(1)
    private val disjointTempStatus = IntArray(1)
    private var queryFrameIndex: Int = 0
    private var latestGpuFrameMs: Float = -1f
    private var surfaceWarmupState: Int = 0 // 0 = fast first frame for SurfaceSyncGroup, 1 = bloom warmup, 2 = steady

    fun resetMotionHistory() {
        lastTrackedActiveCount = 0
    }

    fun screenToWorldX(screenX: Float): Float {
        val centerNdcX = (screenX / viewportWidth.toFloat()) * 2f - 1f
        return (centerNdcX / ndcScaleX.coerceAtLeast(1e-5f)) + worldWidth * 0.5f
    }

    fun screenToWorldY(screenY: Float): Float {
        // Android touch Y is top-down while OpenGL NDC Y is bottom-up
        val centerNdcY = 1f - (screenY / viewportHeight.toFloat()) * 2f
        return (centerNdcY / ndcScaleY.coerceAtLeast(1e-5f)) + worldHeight * 0.5f
    }

    override fun onSurfaceCreated() {
        shaderManager.resetHandleOnContextLost()
        frameBufferPool.resetOnContextLost()
        vaoIds[0] = 0
        vaoIds[1] = 0
        vboIds[0] = 0
        vboIds[1] = 0
        vboIds[2] = 0
        instanceWriteSlot = 0
        lastCommittedInstanceVboId = 0
        for (i in 0 until QUERY_RING_SIZE) {
            timerQueryIds[i] = 0
            timerQueryPending[i] = false
        }
        latestGpuFrameMs = -1f
        queryFrameIndex = 0
        surfaceWarmupState = 0
        lastTrackedActiveCount = 0
        frameTimeTracker.reset()

        GLES30.glClearColor(0.043f, 0.063f, 0.125f, 1.0f)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        shaderManager.createProgram(VERTEX_SHADER_SRC, FRAGMENT_SHADER_SRC)
        uWorldCenterLoc = shaderManager.getUniformLocation("uWorldCenter")
        uNdcScaleLoc = shaderManager.getUniformLocation("uNdcScale")
        uPixelsPerWorldUnitLoc = shaderManager.getUniformLocation("uPixelsPerWorldUnit")
        uQualityModeLoc = shaderManager.getUniformLocation("uQualityMode")
        uPaletteModeLoc = shaderManager.getUniformLocation("uPaletteMode")

        GLES30.glGenVertexArrays(2, vaoIds, 0)
        GLES30.glGenBuffers(3, vboIds, 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboIds[0])
        quadVerticesBuffer.position(0)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            QUAD_VERTICES.size * 4,
            quadVerticesBuffer,
            GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        for (slot in 0 until 2) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboIds[1 + slot])
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                maxParticles * STRIDE_BYTES,
                null,
                GLES30.GL_STREAM_DRAW
            )

            GLES30.glBindVertexArray(vaoIds[slot])

            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboIds[0])
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
            GLES30.glVertexAttribDivisor(0, 0)

            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboIds[1 + slot])
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, STRIDE_BYTES, 0)
            GLES30.glVertexAttribDivisor(1, 1)

            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, STRIDE_BYTES, 12)
            GLES30.glVertexAttribDivisor(2, 1)

            GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 2, GLES30.GL_FLOAT, false, STRIDE_BYTES, 16)
            GLES30.glVertexAttribDivisor(3, 1)

            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            GLES30.glBindVertexArray(0)
        }
        lastCommittedInstanceVboId = vboIds[1]

        bloomRenderer.onSurfaceCreated()
        colliderRenderer.onSurfaceCreated()

        sharedHandles.particleProgramId = shaderManager.programId
        sharedHandles.quadVboId = vboIds[0]
        sharedHandles.instanceVboId = vboIds[1]
        sharedHandles.particleDrawCount = 0
        sharedHandles.instanceStrideBytes = STRIDE_BYTES
        sharedHandles.colliderProgramId = colliderRenderer.sharedProgramId
        sharedHandles.colliderVboId = 0
        sharedHandles.colliderVertexCount = 0
        sharedHandles.colliderStrideBytes = STRIDE_BYTES
        sharedHandles.worldWidth = worldWidth
        sharedHandles.worldHeight = worldHeight
        sharedHandles.generationId += 1L

        val extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        isGpuTimingSupported = extensions.contains("GL_EXT_disjoint_timer_query")
        if (isGpuTimingSupported) {
            GLES30.glGenQueries(QUERY_RING_SIZE, timerQueryIds, 0)
            GLES30.glGetIntegerv(GL_GPU_DISJOINT_EXT, disjointTempStatus, 0)
        }
    }

    override fun onSurfaceChanged(width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)

        val w = viewportWidth.toFloat()
        val h = viewportHeight.toFloat()
        scaleToPixels = min(w / worldWidth, h / worldHeight)
        ndcScaleX = (2f * scaleToPixels) / w
        ndcScaleY = (2f * scaleToPixels) / h

        // Reconfigure offscreen FBOs cleanly when viewport size changes
        frameBufferPool.release()
    }

    override fun renderFrame(snapshot: RenderSnapshot, quality: QualityTier): RenderMetrics {
        val cpuStartNs = System.nanoTime()

        val writeSlot = queryFrameIndex % QUERY_RING_SIZE
        val readSlot = (queryFrameIndex + 1) % QUERY_RING_SIZE

        if (isGpuTimingSupported) {
            if (timerQueryPending[readSlot]) {
                GLES30.glGetQueryObjectuiv(
                    timerQueryIds[readSlot],
                    GLES30.GL_QUERY_RESULT_AVAILABLE,
                    queryTempResult,
                    0
                )
                if (queryTempResult[0] != 0) {
                    GLES30.glGetIntegerv(GL_GPU_DISJOINT_EXT, disjointTempStatus, 0)
                    if (disjointTempStatus[0] == 0) {
                        GLES30.glGetQueryObjectuiv(
                            timerQueryIds[readSlot],
                            GLES30.GL_QUERY_RESULT,
                            queryTempResult,
                            0
                        )
                        val elapsedNs = queryTempResult[0].toLong() and 0xFFFFFFFFL
                        latestGpuFrameMs = elapsedNs / 1_000_000f
                    }
                    timerQueryPending[readSlot] = false
                }
            }
            GLES30.glBeginQuery(GL_TIME_ELAPSED_EXT, timerQueryIds[writeSlot])
        }

        val palette = colorPalette
        val drawCount = packActiveInstances(snapshot, palette)
        val instanceSlot = instanceWriteSlot
        if (drawCount > 0) {
            uploadInstanceBuffer(instanceSlot, drawCount)
            lastCommittedInstanceVboId = vboIds[1 + instanceSlot]
            instanceWriteSlot = 1 - instanceWriteSlot
        }

        val isWarmupFirstFrame = surfaceWarmupState == 0 && !isSharedContextRecordingActive
        val effectiveQuality = when {
            isWarmupFirstFrame -> QualityTier.LOW
            quality == QualityTier.LOW -> {
                frameBufferPool.ensureConfigured(viewportWidth, viewportHeight, QualityTier.LOW)
                QualityTier.LOW
            }
            else -> {
                bloomRenderer.ensureInitialized()
                val fboReady = frameBufferPool.ensureConfigured(viewportWidth, viewportHeight, quality)
                if (fboReady) quality else QualityTier.LOW
            }
        }

        when (effectiveQuality) {
            QualityTier.LOW -> {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
                GLES30.glClearColor(0.043f, 0.063f, 0.125f, 1.0f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                colliderRenderer.render(
                    colliders = activeColliders,
                    worldWidth = worldWidth,
                    worldHeight = worldHeight,
                    ndcScaleX = ndcScaleX,
                    ndcScaleY = ndcScaleY,
                    guideOverlay = activeGuideOverlay
                )

                if (drawCount > 0) {
                    // Simple additive glow for LOW quality without FBO passes
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
                    drawParticles(instanceSlot, drawCount, effectiveQuality, palette)
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                }
            }

            QualityTier.MEDIUM -> {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frameBufferPool.sceneFbo)
                GLES30.glViewport(0, 0, frameBufferPool.sceneWidth, frameBufferPool.sceneHeight)
                GLES30.glClearColor(0.043f, 0.063f, 0.125f, 1.0f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                colliderRenderer.render(
                    colliders = activeColliders,
                    worldWidth = worldWidth,
                    worldHeight = worldHeight,
                    ndcScaleX = ndcScaleX,
                    ndcScaleY = ndcScaleY,
                    guideOverlay = activeGuideOverlay
                )

                if (drawCount > 0) {
                    drawParticles(instanceSlot, drawCount, effectiveQuality, palette)
                }

                bloomRenderer.executeBloomAndComposite(
                    pool = frameBufferPool,
                    sourceSceneTex = frameBufferPool.sceneTex,
                    screenWidth = viewportWidth,
                    screenHeight = viewportHeight,
                    bloomStrength = 0.72f
                )
            }

            QualityTier.HIGH -> {
                val writeFbo = frameBufferPool.getTrailWriteFbo()
                val writeTex = frameBufferPool.getTrailWriteTex()
                val readTex = frameBufferPool.getTrailReadTex()

                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, writeFbo)
                GLES30.glViewport(0, 0, frameBufferPool.sceneWidth, frameBufferPool.sceneHeight)
                bloomRenderer.drawTrailDecayPass(readTex, decayFactor = 0.78f)

                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                colliderRenderer.render(
                    colliders = activeColliders,
                    worldWidth = worldWidth,
                    worldHeight = worldHeight,
                    ndcScaleX = ndcScaleX,
                    ndcScaleY = ndcScaleY,
                    guideOverlay = activeGuideOverlay
                )

                if (drawCount > 0) {
                    drawParticles(instanceSlot, drawCount, effectiveQuality, palette)
                }

                frameBufferPool.swapTrailBuffers()

                bloomRenderer.executeBloomAndComposite(
                    pool = frameBufferPool,
                    sourceSceneTex = writeTex,
                    screenWidth = viewportWidth,
                    screenHeight = viewportHeight,
                    bloomStrength = 0.90f
                )
            }
        }

        sharedHandles.particleProgramId = shaderManager.programId
        sharedHandles.quadVboId = vboIds[0]
        sharedHandles.instanceVboId = lastCommittedInstanceVboId
        sharedHandles.particleDrawCount = drawCount
        sharedHandles.paletteShaderIndex = palette.shaderIndex
        sharedHandles.qualityOrdinal = effectiveQuality.ordinal
        sharedHandles.colliderProgramId = colliderRenderer.sharedProgramId
        sharedHandles.colliderVboId = colliderRenderer.lastCommittedVboId
        sharedHandles.colliderVertexCount = colliderRenderer.lastCommittedVertexCount
        sharedHandles.worldWidth = worldWidth
        sharedHandles.worldHeight = worldHeight
        if (isSharedContextRecordingActive) {
            GLES30.glFlush()
        }

        if (isGpuTimingSupported) {
            GLES30.glEndQuery(GL_TIME_ELAPSED_EXT)
            timerQueryPending[writeSlot] = true
            queryFrameIndex++
        }

        val frameEndNs = System.nanoTime()
        val cpuSubmitMs = (frameEndNs - cpuStartNs) / 1_000_000f
        val reportedGpuMs = if (isGpuTimingSupported) latestGpuFrameMs else -1f

        frameTimeTracker.recordFrame(
            frameTimestampNs = frameEndNs,
            cpuSubmitMs = cpuSubmitMs,
            gpuFrameMs = reportedGpuMs
        )

        if (surfaceWarmupState == 0) {
            surfaceWarmupState = 1
        } else if (surfaceWarmupState == 1) {
            // Reset one-time FBO/Bloom shader compilation spike so telemetry & AdaptiveQualityGuard measure steady-state frames
            frameTimeTracker.reset()
            surfaceWarmupState = 2
        }

        return RenderMetrics(
            cpuSubmitMs = cpuSubmitMs,
            gpuFrameMs = reportedGpuMs,
            isGpuTimingSupported = isGpuTimingSupported,
            p50FrameMs = frameTimeTracker.p50FrameMs,
            p95FrameMs = frameTimeTracker.p95FrameMs,
            p99FrameMs = frameTimeTracker.p99FrameMs,
            sampleCount = frameTimeTracker.sampleCount
        )
    }

    fun release() {
        frameBufferPool.release()
        bloomRenderer.release()
        colliderRenderer.release()

        if (vaoIds[0] != 0 || vaoIds[1] != 0) {
            GLES30.glDeleteVertexArrays(2, vaoIds, 0)
            vaoIds[0] = 0
            vaoIds[1] = 0
        }
        if (vboIds[0] != 0 || vboIds[1] != 0 || vboIds[2] != 0) {
            GLES30.glDeleteBuffers(3, vboIds, 0)
            vboIds[0] = 0
            vboIds[1] = 0
            vboIds[2] = 0
        }
        sharedHandles.particleProgramId = 0
        sharedHandles.quadVboId = 0
        sharedHandles.instanceVboId = 0
        sharedHandles.particleDrawCount = 0
        sharedHandles.colliderProgramId = 0
        sharedHandles.colliderVboId = 0
        sharedHandles.colliderVertexCount = 0

        if (isGpuTimingSupported && timerQueryIds[0] != 0) {
            GLES30.glDeleteQueries(QUERY_RING_SIZE, timerQueryIds, 0)
            for (i in 0 until QUERY_RING_SIZE) {
                timerQueryIds[i] = 0
                timerQueryPending[i] = false
            }
        }
        shaderManager.deleteProgram()
    }

    private fun uploadInstanceBuffer(slot: Int, drawCount: Int) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboIds[1 + slot])
        instanceIntBuffer.position(0)
        instanceIntBuffer.put(stagingInts, 0, drawCount * INTS_PER_INSTANCE)
        instanceByteBuffer.position(0)
        instanceByteBuffer.limit(drawCount * STRIDE_BYTES)
        GLES30.glBufferSubData(
            GLES30.GL_ARRAY_BUFFER,
            0,
            drawCount * STRIDE_BYTES,
            instanceByteBuffer
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawParticles(slot: Int, drawCount: Int, quality: QualityTier, palette: ColorPalette) {
        shaderManager.use()
        GLES30.glUniform2f(uWorldCenterLoc, worldWidth * 0.5f, worldHeight * 0.5f)
        GLES30.glUniform2f(uNdcScaleLoc, ndcScaleX, ndcScaleY)
        GLES30.glUniform1f(uPixelsPerWorldUnitLoc, scaleToPixels)
        GLES30.glUniform1i(uQualityModeLoc, quality.ordinal)
        GLES30.glUniform1i(uPaletteModeLoc, palette.shaderIndex)

        GLES30.glBindVertexArray(vaoIds[slot])
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, drawCount)
        GLES30.glBindVertexArray(0)
    }

    private fun packActiveInstances(snapshot: RenderSnapshot, palette: ColorPalette): Int {
        val count = snapshot.activeCount.coerceAtMost(maxParticles)
        if (count <= 0) {
            lastTrackedActiveCount = 0
            return 0
        }

        val posX = snapshot.renderPosX
        val posY = snapshot.renderPosY
        val rad = snapshot.radius
        val col = snapshot.colorPacked
        val flg = snapshot.flags
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        val glowBit = ParticleData.FLAG_GLOW.toInt()
        val computeHeat = palette == ColorPalette.VELOCITY_HEATMAP
        val hasValidHistory = lastTrackedActiveCount == count

        var drawCount = 0
        var out = 0
        for (i in 0 until count) {
            val f = flg[i].toInt()
            if ((f and activeBit) == 0) continue

            val px = posX[i]
            val py = posY[i]
            val glowVal = if ((f and glowBit) != 0) 1f else 0f

            var heatNorm = 0f
            if (computeHeat) {
                if (hasValidHistory) {
                    val dx = px - prevRenderX[i]
                    val dy = py - prevRenderY[i]
                    val disp = sqrt(dx * dx + dy * dy)
                    heatNorm = (disp * 2.2f).coerceIn(0f, 1f)
                }
                prevRenderX[i] = px
                prevRenderY[i] = py
            }

            stagingInts[out] = java.lang.Float.floatToRawIntBits(px)
            stagingInts[out + 1] = java.lang.Float.floatToRawIntBits(py)
            stagingInts[out + 2] = java.lang.Float.floatToRawIntBits(rad[i])
            stagingInts[out + 3] = col[i]
            stagingInts[out + 4] = java.lang.Float.floatToRawIntBits(glowVal)
            stagingInts[out + 5] = java.lang.Float.floatToRawIntBits(heatNorm)
            out += INTS_PER_INSTANCE
            drawCount++
        }

        lastTrackedActiveCount = if (computeHeat) count else 0
        return drawCount
    }

    companion object {
        private const val INTS_PER_INSTANCE = 6
        private const val STRIDE_BYTES = 24
        private const val QUERY_RING_SIZE = 3

        private const val GL_TIME_ELAPSED_EXT = 0x88BF
        private const val GL_GPU_DISJOINT_EXT = 0x8FBB

        private val QUAD_VERTICES = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )

        private const val VERTEX_SHADER_SRC = """#version 300 es
layout(location = 0) in vec2 aCorner;
layout(location = 1) in vec3 aPosRadius;
layout(location = 2) in vec4 aColor;
layout(location = 3) in vec2 aMeta;

uniform vec2 uWorldCenter;
uniform vec2 uNdcScale;
uniform float uPixelsPerWorldUnit;
uniform int uPaletteMode;

out vec2 vLocalCoord;
out vec4 vColor;
out float vPixelRadius;
out float vGlow;

vec3 mapPaletteColor(vec3 orig, float heat) {
    if (uPaletteMode == 0) {
        // Neon Cyan-Magenta
        float t = clamp(orig.r * 0.7 + orig.b * 0.3, 0.0, 1.0);
        vec3 cyan = vec3(0.05, 0.92, 1.0);
        vec3 magenta = vec3(0.98, 0.20, 0.82);
        return mix(orig, mix(cyan, magenta, t), 0.45);
    } else if (uPaletteMode == 1) {
        // Solar Fire
        float t = fract(orig.r * 0.55 + orig.g * 0.35 + orig.b * 0.25);
        vec3 ember = vec3(0.95, 0.20, 0.05);
        vec3 gold = vec3(1.0, 0.88, 0.32);
        return mix(ember, gold, t);
    } else if (uPaletteMode == 2) {
        // Pastel
        return mix(orig, vec3(0.92, 0.90, 0.98), 0.48);
    } else {
        // Velocity Heatmap
        vec3 cold = vec3(0.08, 0.32, 0.92);
        vec3 mid = vec3(0.10, 0.92, 0.72);
        vec3 warm = vec3(1.0, 0.62, 0.08);
        vec3 hot = vec3(1.0, 0.96, 0.88);
        if (heat < 0.33) {
            return mix(cold, mid, heat / 0.33);
        } else if (heat < 0.70) {
            return mix(mid, warm, (heat - 0.33) / 0.37);
        } else {
            return mix(warm, hot, (heat - 0.70) / 0.30);
        }
    }
}

void main() {
    float r = max(aPosRadius.z, 0.01);
    vec2 worldPos = aPosRadius.xy + aCorner * r;
    vec2 ndcPos = (worldPos - uWorldCenter) * uNdcScale;
    gl_Position = vec4(ndcPos, 0.0, 1.0);
    vLocalCoord = aCorner;

    vec4 orig = aColor.bgra;
    vColor = vec4(mapPaletteColor(orig.rgb, aMeta.y), orig.a);
    vPixelRadius = r * uPixelsPerWorldUnit;
    vGlow = aMeta.x;
}
"""

        private const val FRAGMENT_SHADER_SRC = """#version 300 es
precision mediump float;

in vec2 vLocalCoord;
in vec4 vColor;
in float vPixelRadius;
in float vGlow;

uniform int uQualityMode;

out vec4 fragColor;

void main() {
    float distSq = dot(vLocalCoord, vLocalCoord);
    if (distSq > 1.0) {
        discard;
    }
    float dist = sqrt(distSq);
    float aa = clamp(1.35 / max(vPixelRadius, 1.0), 0.02, 0.35);
    float alpha = 1.0 - smoothstep(1.0 - aa, 1.0, dist);

    if (uQualityMode == 0) {
        float lowBoost = (vGlow > 0.5) ? 1.15 : 0.85;
        fragColor = vec4(min(vColor.rgb * lowBoost, 1.0), vColor.a * alpha * 0.78);
        return;
    }

    float glowGain = (vGlow > 0.5) ? 1.42 : 1.0;
    float core = mix(0.82, 1.12, 1.0 - distSq) * glowGain;
    fragColor = vec4(min(vColor.rgb * core, 1.0), vColor.a * alpha);
}
"""
    }
}
