package com.example.core.rendering

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Multi-pass OpenGL ES 3.0 post-processing pipeline:
 * 1) Optional motion-trail decay pass (HIGH quality)
 * 2) Brightness threshold extraction pass
 * 3) Dual-pass separable Gaussian blur over ping-pong FBOs
 * 4) Filmic ACES tone-mapping + additive bloom composite to default framebuffer
 */
class BloomRenderer {

    private val trailDecayShader = ShaderManager()
    private val thresholdShader = ShaderManager()
    private val blurShader = ShaderManager()
    private val compositeShader = ShaderManager()

    private val quadVao = IntArray(1)
    private val quadVbo = IntArray(1)

    private val fullScreenQuadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(FULLSCREEN_QUAD.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(FULLSCREEN_QUAD)
            position(0)
        }

    // Uniform locations
    private var uDecayTexLoc = -1
    private var uDecayFactorLoc = -1
    private var uDecayBgLoc = -1

    private var uThreshTexLoc = -1
    private var uThreshLevelLoc = -1
    private var uThreshKneeLoc = -1
    private var uThreshBoostLoc = -1

    private var uBlurTexLoc = -1
    private var uBlurDirectionLoc = -1

    private var uCompSceneLoc = -1
    private var uCompBloomLoc = -1
    private var uCompBloomStrengthLoc = -1

    var isInitialized: Boolean = false
        private set

    fun onSurfaceCreated() {
        trailDecayShader.resetHandleOnContextLost()
        thresholdShader.resetHandleOnContextLost()
        blurShader.resetHandleOnContextLost()
        compositeShader.resetHandleOnContextLost()
        quadVao[0] = 0
        quadVbo[0] = 0
        isInitialized = false
    }

    fun ensureInitialized() {
        if (isInitialized) return

        trailDecayShader.createProgram(QUAD_VS, TRAIL_DECAY_FS)
        uDecayTexLoc = trailDecayShader.getUniformLocation("uPrevTrail")
        uDecayFactorLoc = trailDecayShader.getUniformLocation("uDecay")
        uDecayBgLoc = trailDecayShader.getUniformLocation("uBgColor")

        thresholdShader.createProgram(QUAD_VS, THRESHOLD_FS)
        uThreshTexLoc = thresholdShader.getUniformLocation("uSceneTex")
        uThreshLevelLoc = thresholdShader.getUniformLocation("uThreshold")
        uThreshKneeLoc = thresholdShader.getUniformLocation("uKnee")
        uThreshBoostLoc = thresholdShader.getUniformLocation("uBoost")

        blurShader.createProgram(QUAD_VS, BLUR_FS)
        uBlurTexLoc = blurShader.getUniformLocation("uInputTex")
        uBlurDirectionLoc = blurShader.getUniformLocation("uTexelStep")

        compositeShader.createProgram(QUAD_VS, COMPOSITE_FS)
        uCompSceneLoc = compositeShader.getUniformLocation("uSceneTex")
        uCompBloomLoc = compositeShader.getUniformLocation("uBloomTex")
        uCompBloomStrengthLoc = compositeShader.getUniformLocation("uBloomStrength")

        GLES30.glGenVertexArrays(1, quadVao, 0)
        GLES30.glGenBuffers(1, quadVbo, 0)

        GLES30.glBindVertexArray(quadVao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo[0])
        fullScreenQuadBuffer.position(0)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            FULLSCREEN_QUAD.size * 4,
            fullScreenQuadBuffer,
            GLES30.GL_STATIC_DRAW
        )
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)

        isInitialized = true
    }

    fun drawTrailDecayPass(prevTrailTex: Int, decayFactor: Float) {
        ensureInitialized()
        GLES30.glDisable(GLES30.GL_BLEND)
        trailDecayShader.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, prevTrailTex)
        GLES30.glUniform1i(uDecayTexLoc, 0)
        GLES30.glUniform1f(uDecayFactorLoc, decayFactor)
        GLES30.glUniform3f(uDecayBgLoc, 0.043f, 0.063f, 0.125f)
        drawFullscreenQuad()
    }

    fun executeBloomAndComposite(
        pool: FrameBufferPool,
        sourceSceneTex: Int,
        screenWidth: Int,
        screenHeight: Int,
        bloomStrength: Float
    ) {
        ensureInitialized()
        GLES30.glDisable(GLES30.GL_BLEND)
        val blurW = pool.blurWidth
        val blurH = pool.blurHeight

        // 1. Brightness Threshold Pass
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, pool.brightFbo)
        GLES30.glViewport(0, 0, blurW, blurH)
        thresholdShader.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceSceneTex)
        GLES30.glUniform1i(uThreshTexLoc, 0)
        GLES30.glUniform1f(uThreshLevelLoc, 0.42f)
        GLES30.glUniform1f(uThreshKneeLoc, 0.18f)
        GLES30.glUniform1f(uThreshBoostLoc, 1.65f)
        drawFullscreenQuad()

        // 2. Dual-pass Separable Gaussian Blur (2 horizontal + 2 vertical iterations)
        blurShader.use()
        var currentInputTex = pool.brightTex
        val invW = 1f / blurW.toFloat()
        val invH = 1f / blurH.toFloat()

        for (pass in 0 until BLUR_ITERATIONS) {
            // Horizontal pass -> pingPong[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, pool.getPingPongFbo(0))
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currentInputTex)
            GLES30.glUniform1i(uBlurTexLoc, 0)
            GLES30.glUniform2f(uBlurDirectionLoc, invW * (1.2f + pass * 0.6f), 0f)
            drawFullscreenQuad()

            // Vertical pass -> pingPong[1]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, pool.getPingPongFbo(1))
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pool.getPingPongTex(0))
            GLES30.glUniform1i(uBlurTexLoc, 0)
            GLES30.glUniform2f(uBlurDirectionLoc, 0f, invH * (1.2f + pass * 0.6f))
            drawFullscreenQuad()

            currentInputTex = pool.getPingPongTex(1)
        }

        // 3. Tone-Mapping & Composite Pass -> Default Screen (FBO 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, screenWidth, screenHeight)
        compositeShader.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceSceneTex)
        GLES30.glUniform1i(uCompSceneLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currentInputTex)
        GLES30.glUniform1i(uCompBloomLoc, 1)
        GLES30.glUniform1f(uCompBloomStrengthLoc, bloomStrength)

        drawFullscreenQuad()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    fun release() {
        if (quadVao[0] != 0) {
            GLES30.glDeleteVertexArrays(1, quadVao, 0)
            quadVao[0] = 0
        }
        if (quadVbo[0] != 0) {
            GLES30.glDeleteBuffers(1, quadVbo, 0)
            quadVbo[0] = 0
        }
        trailDecayShader.deleteProgram()
        thresholdShader.deleteProgram()
        blurShader.deleteProgram()
        compositeShader.deleteProgram()
        isInitialized = false
    }

    private fun drawFullscreenQuad() {
        GLES30.glBindVertexArray(quadVao[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    companion object {
        private const val BLUR_ITERATIONS = 2

        private val FULLSCREEN_QUAD = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )

        private const val QUAD_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;

out vec2 vUv;

void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vUv = aUv;
}
"""

        private const val TRAIL_DECAY_FS = """#version 300 es
precision mediump float;

in vec2 vUv;
uniform sampler2D uPrevTrail;
uniform float uDecay;
uniform vec3 uBgColor;

out vec4 fragColor;

void main() {
    vec3 prev = texture(uPrevTrail, vUv).rgb;
    vec3 faded = mix(uBgColor, prev, uDecay);
    fragColor = vec4(faded, 1.0);
}
"""

        private const val THRESHOLD_FS = """#version 300 es
precision mediump float;

in vec2 vUv;
uniform sampler2D uSceneTex;
uniform float uThreshold;
uniform float uKnee;
uniform float uBoost;

out vec4 fragColor;

void main() {
    vec3 col = texture(uSceneTex, vUv).rgb;
    float lum = dot(col, vec3(0.2126, 0.7152, 0.0722));
    float weight = smoothstep(uThreshold - uKnee, uThreshold + uKnee, lum);
    fragColor = vec4(col * weight * uBoost, 1.0);
}
"""

        private const val BLUR_FS = """#version 300 es
precision mediump float;

in vec2 vUv;
uniform sampler2D uInputTex;
uniform vec2 uTexelStep;

out vec4 fragColor;

void main() {
    vec3 acc = texture(uInputTex, vUv).rgb * 0.227027;
    vec2 step1 = uTexelStep * 1.384615;
    vec2 step2 = uTexelStep * 3.230769;
    acc += texture(uInputTex, vUv + step1).rgb * 0.316216;
    acc += texture(uInputTex, vUv - step1).rgb * 0.316216;
    acc += texture(uInputTex, vUv + step2).rgb * 0.070270;
    acc += texture(uInputTex, vUv - step2).rgb * 0.070270;
    fragColor = vec4(acc, 1.0);
}
"""

        private const val COMPOSITE_FS = """#version 300 es
precision mediump float;

in vec2 vUv;
uniform sampler2D uSceneTex;
uniform sampler2D uBloomTex;
uniform float uBloomStrength;

out vec4 fragColor;

vec3 acesToneMap(vec3 x) {
    const float a = 2.51;
    const float b = 0.03;
    const float c = 2.43;
    const float d = 0.59;
    const float e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

void main() {
    vec3 scene = texture(uSceneTex, vUv).rgb;
    vec3 bloom = texture(uBloomTex, vUv).rgb;
    vec3 hdr = scene + bloom * uBloomStrength;
    vec3 mapped = acesToneMap(hdr * 1.08);
    fragColor = vec4(mapped, 1.0);
}
"""
    }
}
