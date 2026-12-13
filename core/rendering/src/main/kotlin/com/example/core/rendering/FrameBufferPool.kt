package com.example.core.rendering

import android.opengl.GLES30
import android.util.Log
import com.example.core.physics.QualityTier

/**
 * Manages lifecycle of offscreen FBOs and color textures for Scene, Trail ping-pong,
 * Brightness Threshold, and Separable Gaussian Blur ping-pong passes.
 * Validates GL_FRAMEBUFFER_COMPLETE on every target and falls back safely on failure.
 */
class FrameBufferPool {

    var sceneFbo: Int = 0
        private set
    var sceneTex: Int = 0
        private set
    var sceneWidth: Int = 0
        private set
    var sceneHeight: Int = 0
        private set

    // Trail ping-pong buffers (HIGH quality only)
    private val trailFbos = IntArray(2)
    private val trailTexs = IntArray(2)
    private var trailReadIndex: Int = 0

    // Brightness threshold + blur ping-pong buffers
    var brightFbo: Int = 0
        private set
    var brightTex: Int = 0
        private set
    private val pingPongFbos = IntArray(2)
    private val pingPongTexs = IntArray(2)
    var blurWidth: Int = 0
        private set
    var blurHeight: Int = 0
        private set

    var isReady: Boolean = false
        private set
    var hasFallbackWarning: Boolean = false
        private set

    private var configuredScreenWidth: Int = 0
    private var configuredScreenHeight: Int = 0
    private var configuredQuality: QualityTier = QualityTier.LOW

    fun ensureConfigured(screenWidth: Int, screenHeight: Int, quality: QualityTier): Boolean {
        if (quality == QualityTier.LOW) {
            if (isReady) release()
            configuredScreenWidth = screenWidth
            configuredScreenHeight = screenHeight
            configuredQuality = quality
            return false
        }

        if (isReady &&
            configuredScreenWidth == screenWidth &&
            configuredScreenHeight == screenHeight &&
            configuredQuality == quality
        ) {
            return true
        }

        release()
        configuredScreenWidth = screenWidth
        configuredScreenHeight = screenHeight
        configuredQuality = quality

        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)

        val targetSceneW = if (quality == QualityTier.HIGH) w else (w / 2).coerceAtLeast(1)
        val targetSceneH = if (quality == QualityTier.HIGH) h else (h / 2).coerceAtLeast(1)
        val targetBlurW = (targetSceneW / 2).coerceAtLeast(1)
        val targetBlurH = (targetSceneH / 2).coerceAtLeast(1)

        sceneWidth = targetSceneW
        sceneHeight = targetSceneH
        blurWidth = targetBlurW
        blurHeight = targetBlurH
        trailReadIndex = 0

        val scenePair = createColorFbo(targetSceneW, targetSceneH) ?: run {
            onFboCreationFailed("sceneFbo (${targetSceneW}x$targetSceneH)")
            return false
        }
        sceneFbo = scenePair.first
        sceneTex = scenePair.second

        if (quality == QualityTier.HIGH) {
            for (i in 0 until 2) {
                val trailPair = createColorFbo(targetSceneW, targetSceneH) ?: run {
                    onFboCreationFailed("trailFbo[$i] (${targetSceneW}x$targetSceneH)")
                    return false
                }
                trailFbos[i] = trailPair.first
                trailTexs[i] = trailPair.second
                clearFbo(trailFbos[i], targetSceneW, targetSceneH)
            }
        }

        val brightPair = createColorFbo(targetBlurW, targetBlurH) ?: run {
            onFboCreationFailed("brightFbo (${targetBlurW}x$targetBlurH)")
            return false
        }
        brightFbo = brightPair.first
        brightTex = brightPair.second

        for (i in 0 until 2) {
            val blurPair = createColorFbo(targetBlurW, targetBlurH) ?: run {
                onFboCreationFailed("pingPongFbo[$i] (${targetBlurW}x$targetBlurH)")
                return false
            }
            pingPongFbos[i] = blurPair.first
            pingPongTexs[i] = blurPair.second
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        isReady = true
        hasFallbackWarning = false
        return true
    }

    fun getTrailReadTex(): Int = trailTexs[trailReadIndex]

    fun getTrailWriteFbo(): Int = trailFbos[1 - trailReadIndex]

    fun getTrailWriteTex(): Int = trailTexs[1 - trailReadIndex]

    fun swapTrailBuffers() {
        trailReadIndex = 1 - trailReadIndex
    }

    fun getPingPongFbo(index: Int): Int = pingPongFbos[index]

    fun getPingPongTex(index: Int): Int = pingPongTexs[index]

    fun resetOnContextLost() {
        sceneFbo = 0
        sceneTex = 0
        brightFbo = 0
        brightTex = 0
        for (i in 0 until 2) {
            trailFbos[i] = 0
            trailTexs[i] = 0
            pingPongFbos[i] = 0
            pingPongTexs[i] = 0
        }
        sceneWidth = 0
        sceneHeight = 0
        blurWidth = 0
        blurHeight = 0
        configuredScreenWidth = 0
        configuredScreenHeight = 0
        trailReadIndex = 0
        isReady = false
    }

    fun release() {
        deleteFboAndTex(sceneFbo, sceneTex)
        sceneFbo = 0
        sceneTex = 0

        deleteFboAndTex(brightFbo, brightTex)
        brightFbo = 0
        brightTex = 0

        for (i in 0 until 2) {
            deleteFboAndTex(trailFbos[i], trailTexs[i])
            trailFbos[i] = 0
            trailTexs[i] = 0

            deleteFboAndTex(pingPongFbos[i], pingPongTexs[i])
            pingPongFbos[i] = 0
            pingPongTexs[i] = 0
        }

        isReady = false
    }

    private fun onFboCreationFailed(label: String) {
        Log.w(TAG, "Framebuffer incomplete for $label; falling back to direct LOW rendering.")
        hasFallbackWarning = true
        release()
    }

    private fun createColorFbo(width: Int, height: Int): Pair<Int, Int>? {
        val fboIds = IntArray(1)
        val texIds = IntArray(1)
        GLES30.glGenFramebuffers(1, fboIds, 0)
        GLES30.glGenTextures(1, texIds, 0)

        val fbo = fboIds[0]
        val tex = texIds[0]
        if (fbo == 0 || tex == 0) {
            deleteFboAndTex(fbo, tex)
            return null
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            width,
            height,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            tex,
            0
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "glCheckFramebufferStatus returned 0x${Integer.toHexString(status)}")
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            deleteFboAndTex(fbo, tex)
            return null
        }

        return fbo to tex
    }

    private fun clearFbo(fbo: Int, width: Int, height: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0.043f, 0.063f, 0.125f, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    private val tempDeleteId = IntArray(1)

    private fun deleteFboAndTex(fbo: Int, tex: Int) {
        if (fbo != 0) {
            tempDeleteId[0] = fbo
            GLES30.glDeleteFramebuffers(1, tempDeleteId, 0)
        }
        if (tex != 0) {
            tempDeleteId[0] = tex
            GLES30.glDeleteTextures(1, tempDeleteId, 0)
        }
    }

    companion object {
        private const val TAG = "ParticleLabFBO"
    }
}
