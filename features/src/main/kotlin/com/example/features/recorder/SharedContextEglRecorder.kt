package com.example.features.recorder

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import androidx.core.content.FileProvider
import com.example.core.rendering.SharedParticleRenderHandles
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min

enum class VideoResolutionPreset(
    val width: Int,
    val height: Int,
    val bitRate: Int,
    val label: String
) {
    HD_720P(720, 1280, 6_000_000, "720p"),
    FHD_1080P(1080, 1920, 12_000_000, "1080p")
}

data class RecordedVideoResult(
    val uri: Uri,
    val displayName: String,
    val durationSec: Float,
    val frameCount: Int,
    val resolutionLabel: String
)

/**
 * Clean offscreen MP4 video exporter using a dedicated EGLContext shared with GLSurfaceView's
 * main GLThread context. Directly reuses GPU shaders and VBOs without CPU-to-GPU asset reloads,
 * excludes all Compose HUD UI overlays, and locks presentation timestamps to fixed 30 FPS
 * simulation intervals even when device load fluctuates.
 */
class SharedContextEglRecorder {

    private val lock = ReentrantLock()
    private val signal = lock.newCondition()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    var recordedDurationSec: Float = 0f
        private set

    @Volatile
    var encodedFrameCount: Int = 0
        private set

    private var encoderThread: Thread? = null
    private var pendingFramesToEncode: Int = 0
    private var simAccumulatorSec: Float = 0f
    private var stopRequested: Boolean = false

    fun startRecording(
        context: Context,
        sharedGlContext: EGLContext,
        handles: SharedParticleRenderHandles,
        preset: VideoResolutionPreset,
        onFinished: (RecordedVideoResult?, String?) -> Unit
    ): Boolean {
        if (sharedGlContext == EGL14.EGL_NO_CONTEXT || handles.particleProgramId == 0) {
            onFinished(null, "OpenGL ES 3.0 context not ready yet.")
            return false
        }

        val appContext = context.applicationContext
        lock.withLock {
            if (isRecording || encoderThread != null) {
                return false
            }
            isRecording = true
            recordedDurationSec = 0f
            encodedFrameCount = 0
            pendingFramesToEncode = 0
            simAccumulatorSec = 0f
            stopRequested = false
        }

        val thread = Thread({
            runEncoderSession(
                context = appContext,
                sharedGlContext = sharedGlContext,
                handles = handles,
                preset = preset,
                onFinished = onFinished
            )
        }, "ParticleLab-EglRecorder")

        lock.withLock {
            encoderThread = thread
        }
        thread.start()
        return true
    }

    /**
     * Called on main GLThread after particles/colliders are rendered and flushed.
     * Accumulates actual simulation time advanced so video PTS stays locked to 30 FPS
     * simulation progress even if rendering dips under heavy load.
     */
    fun onSimulationStepAdvanced(simDeltaSec: Float) {
        if (!isRecording || simDeltaSec <= 0f) return
        lock.withLock {
            if (!isRecording || stopRequested) return
            simAccumulatorSec += simDeltaSec.coerceAtMost(0.25f)
            var added = 0
            while (simAccumulatorSec >= FRAME_INTERVAL_SEC && added < MAX_CATCHUP_FRAMES_PER_TICK) {
                simAccumulatorSec -= FRAME_INTERVAL_SEC
                pendingFramesToEncode++
                added++
            }
            if (pendingFramesToEncode > MAX_PENDING_QUEUE) {
                pendingFramesToEncode = MAX_PENDING_QUEUE
            }
            if (added > 0) {
                signal.signalAll()
            }
        }
    }

    /**
     * Safely stops encoding, flushes EOS, finalizes MP4 muxing, and releases EGL/MediaCodec
     * resources. Idempotent and safe to invoke from Stop button, onPause, or onDestroy.
     */
    fun stopRecording(waitForCompletion: Boolean = true) {
        val threadToJoin: Thread?
        lock.withLock {
            if (!isRecording && encoderThread == null) return
            stopRequested = true
            signal.signalAll()
            threadToJoin = encoderThread
        }
        if (waitForCompletion && threadToJoin != null && Thread.currentThread() !== threadToJoin) {
            try {
                threadToJoin.join(4000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun runEncoderSession(
        context: Context,
        sharedGlContext: EGLContext,
        handles: SharedParticleRenderHandles,
        preset: VideoResolutionPreset,
        onFinished: (RecordedVideoResult?, String?) -> Unit
    ) {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "ParticleLab_${timestamp}_${preset.label}.mp4"

        var mediaCodec: MediaCodec? = null
        var inputSurface: Surface? = null
        var mediaMuxer: MediaMuxer? = null
        var outputTarget: OutputTarget? = null

        var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        var codecStarted = false
        var muxerStarted = false
        var trackIndex = -1
        var frameIdx = 0
        var lastMuxedPtsUs = -1L
        var sessionError: String? = null

        val particleVao = IntArray(1)
        val colliderVao = IntArray(1)
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            val target = openOutputTarget(context, displayName)
            outputTarget = target

            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                preset.width,
                preset.height
            ).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, preset.bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, TARGET_FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            mediaCodec = codec
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            inputSurface = surface
            codec.start()
            codecStarted = true

            val muxer = target.createMuxer()
            mediaMuxer = muxer

            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                throw IllegalStateException("eglGetDisplay failed")
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                throw IllegalStateException("eglInitialize failed")
            }

            val eglConfig = chooseRecordableConfig(eglDisplay)
            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL14.EGL_NONE
            )
            eglContext = EGL14.eglCreateContext(
                eglDisplay,
                eglConfig,
                sharedGlContext,
                contextAttribs,
                0
            )
            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                throw IllegalStateException("eglCreateContext (shared GLES3) failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            }

            val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay,
                eglConfig,
                surface,
                surfaceAttribs,
                0
            )
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                throw IllegalStateException("eglCreateWindowSurface failed")
            }

            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                throw IllegalStateException("eglMakeCurrent failed")
            }

            GLES30.glGenVertexArrays(1, particleVao, 0)
            GLES30.glGenVertexArrays(1, colliderVao, 0)

            var cachedGenId = -1L
            var uParticleWorldCenter = -1
            var uParticleNdcScale = -1
            var uParticlePixelsPerWorld = -1
            var uParticleQuality = -1
            var uParticlePalette = -1
            var uColliderWorldCenter = -1
            var uColliderNdcScale = -1

            var boundQuadVbo = 0
            var boundInstanceVbo = 0
            var boundColliderVbo = 0

            val w = preset.width.toFloat()
            val h = preset.height.toFloat()

            // Main allocation-free encoder loop
            while (true) {
                val shouldDraw = lock.withLock {
                    while (pendingFramesToEncode <= 0 && !stopRequested) {
                        signal.await()
                    }
                    if (pendingFramesToEncode > 0) {
                        pendingFramesToEncode--
                        true
                    } else {
                        false
                    }
                }

                if (!shouldDraw) break

                val pProg = handles.particleProgramId
                if (pProg == 0) continue

                if (cachedGenId != handles.generationId) {
                    cachedGenId = handles.generationId
                    uParticleWorldCenter = GLES30.glGetUniformLocation(pProg, "uWorldCenter")
                    uParticleNdcScale = GLES30.glGetUniformLocation(pProg, "uNdcScale")
                    uParticlePixelsPerWorld = GLES30.glGetUniformLocation(pProg, "uPixelsPerWorldUnit")
                    uParticleQuality = GLES30.glGetUniformLocation(pProg, "uQualityMode")
                    uParticlePalette = GLES30.glGetUniformLocation(pProg, "uPaletteMode")

                    val cProg = handles.colliderProgramId
                    if (cProg != 0) {
                        uColliderWorldCenter = GLES30.glGetUniformLocation(cProg, "uWorldCenter")
                        uColliderNdcScale = GLES30.glGetUniformLocation(cProg, "uNdcScale")
                    }
                    boundQuadVbo = 0
                    boundInstanceVbo = 0
                    boundColliderVbo = 0
                }

                val worldW = handles.worldWidth.coerceAtLeast(1f)
                val worldH = handles.worldHeight.coerceAtLeast(1f)
                val scaleToPixels = min(w / worldW, h / worldH)
                val ndcScaleX = (2f * scaleToPixels) / w
                val ndcScaleY = (2f * scaleToPixels) / h

                GLES30.glViewport(0, 0, preset.width, preset.height)
                GLES30.glDisable(GLES30.GL_DEPTH_TEST)
                GLES30.glClearColor(0.043f, 0.063f, 0.125f, 1.0f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                GLES30.glEnable(GLES30.GL_BLEND)

                // 1. Draw Colliders & Guides using shared collider VBO & program
                val cProg = handles.colliderProgramId
                val cVbo = handles.colliderVboId
                val cVerts = handles.colliderVertexCount
                if (cProg != 0 && cVbo != 0 && cVerts > 0) {
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                    GLES30.glUseProgram(cProg)
                    GLES30.glUniform2f(uColliderWorldCenter, worldW * 0.5f, worldH * 0.5f)
                    GLES30.glUniform2f(uColliderNdcScale, ndcScaleX, ndcScaleY)
                    GLES30.glLineWidth(2.5f)

                    if (boundColliderVbo != cVbo) {
                        val cStride = handles.colliderStrideBytes
                        GLES30.glBindVertexArray(colliderVao[0])
                        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cVbo)
                        GLES30.glEnableVertexAttribArray(0)
                        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, cStride, 0)
                        GLES30.glEnableVertexAttribArray(1)
                        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, cStride, 8)
                        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
                        boundColliderVbo = cVbo
                    } else {
                        GLES30.glBindVertexArray(colliderVao[0])
                    }
                    GLES30.glDrawArrays(GLES30.GL_LINES, 0, cVerts)
                    GLES30.glBindVertexArray(0)
                }

                // 2. Draw Instanced Particles using shared quad + instance VBOs & program
                val pQuadVbo = handles.quadVboId
                val pInstVbo = handles.instanceVboId
                val pDrawCount = handles.particleDrawCount
                if (pQuadVbo != 0 && pInstVbo != 0 && pDrawCount > 0) {
                    val qualityOrd = handles.qualityOrdinal
                    if (qualityOrd == 0) {
                        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
                    } else {
                        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                    }

                    GLES30.glUseProgram(pProg)
                    GLES30.glUniform2f(uParticleWorldCenter, worldW * 0.5f, worldH * 0.5f)
                    GLES30.glUniform2f(uParticleNdcScale, ndcScaleX, ndcScaleY)
                    GLES30.glUniform1f(uParticlePixelsPerWorld, scaleToPixels)
                    GLES30.glUniform1i(uParticleQuality, qualityOrd)
                    GLES30.glUniform1i(uParticlePalette, handles.paletteShaderIndex)

                    if (boundQuadVbo != pQuadVbo || boundInstanceVbo != pInstVbo) {
                        val pStride = handles.instanceStrideBytes
                        GLES30.glBindVertexArray(particleVao[0])

                        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pQuadVbo)
                        GLES30.glEnableVertexAttribArray(0)
                        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
                        GLES30.glVertexAttribDivisor(0, 0)

                        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pInstVbo)
                        GLES30.glEnableVertexAttribArray(1)
                        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, pStride, 0)
                        GLES30.glVertexAttribDivisor(1, 1)

                        GLES30.glEnableVertexAttribArray(2)
                        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, pStride, 12)
                        GLES30.glVertexAttribDivisor(2, 1)

                        GLES30.glEnableVertexAttribArray(3)
                        GLES30.glVertexAttribPointer(3, 2, GLES30.GL_FLOAT, false, pStride, 16)
                        GLES30.glVertexAttribDivisor(3, 1)

                        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
                        boundQuadVbo = pQuadVbo
                        boundInstanceVbo = pInstVbo
                    } else {
                        GLES30.glBindVertexArray(particleVao[0])
                    }

                    GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, pDrawCount)
                    GLES30.glBindVertexArray(0)
                }

                val ptsNs = frameIdx.toLong() * FRAME_INTERVAL_NS
                EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
                EGL14.eglSwapBuffers(eglDisplay, eglSurface)

                frameIdx++
                encodedFrameCount = frameIdx
                recordedDurationSec = frameIdx * FRAME_INTERVAL_SEC

                // Non-blocking drain step
                val drainResult = drainEncoder(
                    codec = codec,
                    muxer = muxer,
                    bufferInfo = bufferInfo,
                    endOfStream = false,
                    muxerStarted = muxerStarted,
                    trackIndex = trackIndex,
                    lastMuxedPtsUs = lastMuxedPtsUs
                )
                muxerStarted = drainResult.muxerStarted
                trackIndex = drainResult.trackIndex
                lastMuxedPtsUs = drainResult.lastMuxedPtsUs
            }

            // Signal EOS and drain remaining packets cleanly
            if (codecStarted) {
                codec.signalEndOfInputStream()
                val eosResult = drainEncoder(
                    codec = codec,
                    muxer = muxer,
                    bufferInfo = bufferInfo,
                    endOfStream = true,
                    muxerStarted = muxerStarted,
                    trackIndex = trackIndex,
                    lastMuxedPtsUs = lastMuxedPtsUs
                )
                muxerStarted = eosResult.muxerStarted
                trackIndex = eosResult.trackIndex
                lastMuxedPtsUs = eosResult.lastMuxedPtsUs
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Offscreen EGL MP4 recording failed", t)
            sessionError = t.message ?: "Recording failed"
        } finally {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
                runCatching {
                    if (EGL14.eglGetCurrentContext() == eglContext) {
                        if (particleVao[0] != 0) GLES30.glDeleteVertexArrays(1, particleVao, 0)
                        if (colliderVao[0] != 0) GLES30.glDeleteVertexArrays(1, colliderVao, 0)
                        EGL14.eglMakeCurrent(
                            eglDisplay,
                            EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_CONTEXT
                        )
                    }
                }
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglSurface != EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglTerminate(eglDisplay) }
            }

            runCatching { inputSurface?.release() }
            if (codecStarted) {
                runCatching { mediaCodec?.stop() }
            }
            runCatching { mediaCodec?.release() }

            var muxerClosedCleanly = false
            if (muxerStarted) {
                muxerClosedCleanly = runCatching { mediaMuxer?.stop() }.isSuccess
            }
            runCatching { mediaMuxer?.release() }

            val validVideo = sessionError == null && muxerClosedCleanly && frameIdx > 0
            runCatching { outputTarget?.finalizeOutput(commit = validVideo) }

            lock.withLock {
                isRecording = false
                stopRequested = false
                pendingFramesToEncode = 0
                simAccumulatorSec = 0f
                encoderThread = null
                signal.signalAll()
            }

            val result = if (validVideo && outputTarget != null) {
                RecordedVideoResult(
                    uri = outputTarget.uri,
                    displayName = displayName,
                    durationSec = frameIdx * FRAME_INTERVAL_SEC,
                    frameCount = frameIdx,
                    resolutionLabel = preset.label
                )
            } else {
                null
            }
            val finalError = when {
                result != null -> null
                sessionError != null -> sessionError
                frameIdx == 0 -> "No frames recorded before stopping."
                else -> "Failed to finalize MP4 file."
            }
            mainHandler.post { onFinished(result, finalError) }
        }
    }

    private data class DrainResult(
        val muxerStarted: Boolean,
        val trackIndex: Int,
        val lastMuxedPtsUs: Long
    )

    private fun drainEncoder(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        endOfStream: Boolean,
        muxerStarted: Boolean,
        trackIndex: Int,
        lastMuxedPtsUs: Long
    ): DrainResult {
        var started = muxerStarted
        var track = trackIndex
        var lastPts = lastMuxedPtsUs
        val timeoutUs = if (endOfStream) 10_000L else 0L
        var eosWaitAttempts = 0

        while (true) {
            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || eosWaitAttempts++ >= 120) {
                        return DrainResult(started, track, lastPts)
                    }
                }
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!started) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                    }
                }
                outputIndex >= 0 -> {
                    val encodedData = codec.getOutputBuffer(outputIndex)
                    if (encodedData != null) {
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0
                        }
                        if (bufferInfo.size > 0 && started && track >= 0) {
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            if (bufferInfo.presentationTimeUs <= lastPts) {
                                bufferInfo.presentationTimeUs = lastPts + 1L
                            }
                            lastPts = bufferInfo.presentationTimeUs
                            muxer.writeSampleData(track, encodedData, bufferInfo)
                        }
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        return DrainResult(started, track, lastPts)
                    }
                }
            }
        }
    }

    private fun chooseRecordableConfig(eglDisplay: EGLDisplay): EGLConfig {
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)

        val recordableAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )

        if (EGL14.eglChooseConfig(eglDisplay, recordableAttribs, 0, configs, 0, 1, numConfigs, 0) &&
            numConfigs[0] > 0 && configs[0] != null
        ) {
            return configs[0]!!
        }

        val fallbackAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        )
        if (EGL14.eglChooseConfig(eglDisplay, fallbackAttribs, 0, configs, 0, 1, numConfigs, 0) &&
            numConfigs[0] > 0 && configs[0] != null
        ) {
            return configs[0]!!
        }
        throw IllegalStateException("No matching EGLConfig found for offscreen MediaCodec surface")
    }

    private interface OutputTarget {
        val uri: Uri
        fun createMuxer(): MediaMuxer
        fun finalizeOutput(commit: Boolean)
    }

    private fun openOutputTarget(context: Context, displayName: String): OutputTarget {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/ParticleLab"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore failed to allocate output MP4 entry")

            val pfd: ParcelFileDescriptor = try {
                resolver.openFileDescriptor(uri, "rw")
                    ?: throw IllegalStateException("MediaStore returned null ParcelFileDescriptor")
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }

            return object : OutputTarget {
                override val uri: Uri = uri
                override fun createMuxer(): MediaMuxer {
                    return MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                }

                override fun finalizeOutput(commit: Boolean) {
                    runCatching { pfd.close() }
                    if (commit) {
                        val readyValues = ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }
                        resolver.update(uri, readyValues, null, null)
                    } else {
                        resolver.delete(uri, null, null)
                    }
                }
            }
        } else {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                ?: context.filesDir
            val outDir = File(baseDir, "ParticleLab").apply { mkdirs() }
            val outFile = File(outDir, displayName)
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            return object : OutputTarget {
                override val uri: Uri = contentUri
                override fun createMuxer(): MediaMuxer {
                    return MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                }

                override fun finalizeOutput(commit: Boolean) {
                    if (!commit && outFile.exists()) {
                        outFile.delete()
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "SharedEglRecorder"
        private const val TARGET_FPS = 30
        private const val FRAME_INTERVAL_SEC = 1f / TARGET_FPS
        private const val FRAME_INTERVAL_NS = 33_333_333L
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val MAX_CATCHUP_FRAMES_PER_TICK = 2
        private const val MAX_PENDING_QUEUE = 4
    }
}
