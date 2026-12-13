package com.example.benchmark

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import com.example.core.audio.LockFreeCollisionAudioQueue
import com.example.core.audio.ProceduralAsmrAudioEngine
import com.example.core.physics.AdaptiveQualityGuard
import com.example.core.physics.BenchmarkMotionSolver
import com.example.core.physics.ColliderBuffer
import com.example.core.physics.CollisionEventBuffer
import com.example.core.physics.GridPhysicsSolver
import com.example.core.physics.IPhysicsSolver
import com.example.core.physics.ParticleData
import com.example.core.physics.PhysicsMetrics
import com.example.core.physics.PhysicsWorld
import com.example.core.physics.QualityTier
import com.example.core.physics.SimulationParams
import com.example.core.physics.StateSnapshot
import com.example.core.rendering.ColorPalette
import com.example.core.rendering.InstancedParticleRenderer
import com.example.core.rendering.VisualGuideOverlayBuffer
import com.example.core.simulation.DestructionSystem
import com.example.core.simulation.IGameplayMode
import com.example.core.simulation.InputEventLog
import com.example.core.simulation.ReplayTimelineManager
import com.example.core.simulation.SimulationController
import com.example.features.hydraulic.HydraulicPressMode
import com.example.features.iris.IrisApertureMode
import com.example.features.recorder.RecordedVideoResult
import com.example.features.recorder.SharedContextEglRecorder
import com.example.features.recorder.VideoResolutionPreset
import com.example.features.sandbox.SandboxMode
import com.example.features.sandbox.SandboxTool
import com.example.features.sweeping.SweepingMultiplierMode
import java.util.concurrent.atomic.AtomicLong
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class ExperienceMode {
    BENCHMARK,
    IRIS,
    SWEEPING,
    HYDRAULIC,
    SANDBOX
}

enum class BenchmarkMode {
    STATIC,
    DYNAMIC,
    COLLISION
}

/**
 * Lock-free SPSC ring queue forwarding UI touch/slider commands to GLThread with zero allocations.
 */
private class SandboxCommandQueue(val capacity: Int = 128) {
    val cmdType = ByteArray(capacity)
    val ax = FloatArray(capacity)
    val ay = FloatArray(capacity)
    val bx = FloatArray(capacity)
    val by = FloatArray(capacity)
    val param = FloatArray(capacity)

    private val writeSeq = AtomicLong(0L)
    private val readSeq = AtomicLong(0L)

    fun enqueue(
        type: Byte,
        x1: Float = 0f,
        y1: Float = 0f,
        x2: Float = 0f,
        y2: Float = 0f,
        value: Float = 0f
    ): Boolean {
        val w = writeSeq.get()
        val r = readSeq.get()
        if (w - r >= capacity.toLong()) return false
        val slot = (w % capacity.toLong()).toInt()
        cmdType[slot] = type
        ax[slot] = x1
        ay[slot] = y1
        bx[slot] = x2
        by[slot] = y2
        param[slot] = value
        writeSeq.lazySet(w + 1L)
        return true
    }

    fun availableCount(): Int = (writeSeq.get() - readSeq.get()).toInt().coerceIn(0, capacity)

    fun readSlot(offset: Int): Int {
        val r = readSeq.get()
        return ((r + offset.toLong()) % capacity.toLong()).toInt()
    }

    fun consume(count: Int) {
        if (count > 0) {
            readSeq.lazySet(readSeq.get() + count.toLong())
        }
    }

    fun clear() {
        readSeq.set(writeSeq.get())
    }

    companion object {
        const val CMD_EMIT: Byte = 1
        const val CMD_ADD_WALL: Byte = 2
        const val CMD_UNDO_WALL: Byte = 3
        const val CMD_CLEAR_WALLS: Byte = 4
        const val CMD_ADD_WELL: Byte = 5
        const val CMD_CLEAR_FIELDS: Byte = 6
        const val CMD_PLACE_PORTAL: Byte = 7
        const val CMD_SET_GRAVITY: Byte = 8
        const val CMD_SET_RESTITUTION: Byte = 9
        const val CMD_CYCLE_REPLICATION: Byte = 10
        const val CMD_TOGGLE_PAUSE: Byte = 11
        const val CMD_CYCLE_SPEED: Byte = 12
        const val CMD_SCRUB_SNAPSHOT: Byte = 13
    }
}

/**
 * Coordinates PhysicsWorld (Single Source of Truth), SimulationController (Phase 4 & 5 modes),
 * LockFreeCollisionAudioQueue + ProceduralAsmrAudioEngine, ReplayTimelineManager, and
 * InstancedParticleRenderer on GLThread with zero per-frame allocations.
 */
class ParticleBenchmarkHarness : GLSurfaceView.Renderer {

    private class SwitchableSolver : IPhysicsSolver {
        val motionSolver = BenchmarkMotionSolver()
        val gridSolver = GridPhysicsSolver()
        var useGridSolver: Boolean = false

        private val active: IPhysicsSolver
            get() = if (useGridSolver) gridSolver else motionSolver

        override fun init(data: ParticleData, worldWidth: Float, worldHeight: Float) {
            motionSolver.init(data, worldWidth, worldHeight)
            gridSolver.init(data, worldWidth, worldHeight)
        }

        override fun step(
            frameDeltaTime: Float,
            params: SimulationParams,
            colliders: ColliderBuffer,
            outEvents: CollisionEventBuffer
        ): PhysicsMetrics = active.step(frameDeltaTime, params, colliders, outEvents)

        override fun interpolateRenderState(alpha: Float, data: ParticleData) {
            active.interpolateRenderState(alpha, data)
        }

        override fun exportSnapshot(
            data: ParticleData,
            colliders: ColliderBuffer,
            outSnapshot: StateSnapshot
        ) {
            active.exportSnapshot(data, colliders, outSnapshot)
        }

        override fun restoreSnapshot(
            inSnapshot: StateSnapshot,
            outData: ParticleData,
            outColliders: ColliderBuffer
        ) {
            active.restoreSnapshot(inSnapshot, outData, outColliders)
        }
    }

    private val switchableSolver = SwitchableSolver()

    private val physicsWorld = PhysicsWorld(
        maxParticles = MAX_PARTICLES,
        typeCount = TYPE_COUNT,
        gridWidth = 128,
        gridHeight = 128,
        maxColliders = MAX_COLLIDERS,
        worldWidth = WORLD_SIZE,
        worldHeight = WORLD_SIZE,
        solver = switchableSolver
    )

    private val destructionSystem = DestructionSystem()
    private val simulationController = SimulationController(physicsWorld, destructionSystem)

    private val irisMode = IrisApertureMode(
        initialParticles = 360,
        maxPhysicalParticles = 8_000,
        maxTotalParticles = 28_000,
        destructionSystem = destructionSystem
    )
    private val sweepingMode = SweepingMultiplierMode(
        initialParticles = 240,
        destructionThreshold = 25_000,
        maxPhysicalParticles = 10_000,
        destructionSystem = destructionSystem
    )
    private val hydraulicMode = HydraulicPressMode(
        particleCount = 3_500,
        pressSpeed = 4.2f,
        minPistonGap = 10.5f,
        criticalPressureThreshold = 1.0f,
        destructionSystem = destructionSystem
    )
    private val sandboxMode = SandboxMode(
        initialParticles = 180,
        maxParticlesBudget = 35_000,
        maxSnapshotSlots = ReplayTimelineManager.DEFAULT_MAX_SNAPSHOTS
    )
    private var replayManagerField: ReplayTimelineManager? = null

    private fun ensureReplayManager(): ReplayTimelineManager {
        val existing = replayManagerField
        if (existing != null) return existing
        return ReplayTimelineManager(
            maxParticles = MAX_PARTICLES,
            typeCount = TYPE_COUNT,
            maxColliders = MAX_COLLIDERS
        ).apply {
            metadataDelegate = sandboxMode
        }.also {
            replayManagerField = it
        }
    }

    private val audioQueue = LockFreeCollisionAudioQueue()
    private val audioEngine = ProceduralAsmrAudioEngine(audioQueue)

    private val renderer = InstancedParticleRenderer(
        maxParticles = MAX_PARTICLES,
        worldWidth = WORLD_SIZE,
        worldHeight = WORLD_SIZE
    )
    private val qualityGuard = AdaptiveQualityGuard()
    private val eglRecorder = SharedContextEglRecorder()
    private val guideOverlay = VisualGuideOverlayBuffer(capacity = 32)
    private val sandboxCommandQueue = SandboxCommandQueue()

    private val benchmarkSimParams = SimulationParams(
        gravityX = 0f,
        gravityY = -24f,
        fixedDt = PhysicsWorld.FIXED_DT,
        maxSubstepsPerFrame = 3,
        maxAccumulator = 0.05f,
        collisionBudgetPerStep = 200_000,
        densityThreshold = 0.85f
    )

    private val zeroGravityParams = SimulationParams(
        gravityX = 0f,
        gravityY = 0f,
        fixedDt = PhysicsWorld.FIXED_DT,
        maxSubstepsPerFrame = 3,
        maxAccumulator = 0.05f,
        collisionBudgetPerStep = 180_000,
        densityThreshold = 0.85f
    )

    private val sweepingParams = SimulationParams(
        gravityX = 0f,
        gravityY = -26f,
        fixedDt = PhysicsWorld.FIXED_DT,
        maxSubstepsPerFrame = 3,
        maxAccumulator = 0.05f,
        collisionBudgetPerStep = 180_000,
        densityThreshold = 0.85f
    )

    // Preallocated mutable params wrapper avoids copying data classes per slider move
    private var activeSandboxGravityY: Float = -18f
    private var sandboxSimParams = SimulationParams(
        gravityX = 0f,
        gravityY = activeSandboxGravityY,
        fixedDt = PhysicsWorld.FIXED_DT,
        maxSubstepsPerFrame = 3,
        maxAccumulator = 0.05f,
        collisionBudgetPerStep = 180_000,
        densityThreshold = 0.85f
    )

    // UI touch gesture state (main thread only)
    private var dragStartWorldX: Float = 0f
    private var dragStartWorldY: Float = 0f
    private var prevTouchWorldX: Float = 0f
    private var prevTouchWorldY: Float = 0f
    private var isDraggingWall: Boolean = false

    @Volatile private var previewWallActive: Boolean = false
    @Volatile private var previewWallX1: Float = 0f
    @Volatile private var previewWallY1: Float = 0f
    @Volatile private var previewWallX2: Float = 0f
    @Volatile private var previewWallY2: Float = 0f

    // UI -> GLThread volatile commands
    @Volatile
    var requestedExperience: ExperienceMode = ExperienceMode.BENCHMARK
        private set

    @Volatile
    var requestedParticleCount: Int = COUNT_10K
        private set

    @Volatile
    var requestedMode: BenchmarkMode = BenchmarkMode.STATIC
        private set

    @Volatile
    var requestedQuality: QualityTier = QualityTier.HIGH
        private set

    @Volatile
    var requestedPalette: ColorPalette = ColorPalette.NEON_CYAN_MAGENTA
        private set

    @Volatile
    var requestedSandboxTool: SandboxTool = SandboxTool.SPAWN
        private set

    @Volatile
    private var requestedResetSeq: Int = 0

    // GLThread-only state
    private var appliedExperience: ExperienceMode = ExperienceMode.BENCHMARK
    private var appliedParticleCount: Int = -1
    private var appliedMode: BenchmarkMode = BenchmarkMode.STATIC
    private var appliedQuality: QualityTier = QualityTier.HIGH
    private var appliedResetSeq: Int = 0
    private var lastFrameStartNs: Long = 0L
    private var uptimeAccumSec: Double = 0.0
    private var lastHeapSampleNs: Long = 0L

    @Volatile
    private var sharedEglContext: EGLContext = EGL14.EGL_NO_CONTEXT

    // GLThread / Shared -> UI volatile scalar telemetry
    @Volatile var currentExperience: ExperienceMode = ExperienceMode.BENCHMARK
        private set
    @Volatile var currentParticleCount: Int = COUNT_10K
        private set
    @Volatile var activeParticleCount: Int = COUNT_10K
        private set
    @Volatile var targetParticleCount: Int = COUNT_10K
        private set
    @Volatile var currentMode: BenchmarkMode = BenchmarkMode.STATIC
        private set
    @Volatile var currentQuality: QualityTier = QualityTier.HIGH
        private set
    @Volatile var currentPalette: ColorPalette = ColorPalette.NEON_CYAN_MAGENTA
        private set
    @Volatile var currentFps: Float = 0f
        private set
    @Volatile var cpuSubmitMs: Float = 0f
        private set
    @Volatile var gpuFrameMs: Float = -1f
        private set
    @Volatile var isGpuTimingSupported: Boolean = false
        private set
    @Volatile var p50FrameMs: Float = 0f
        private set
    @Volatile var p95FrameMs: Float = 0f
        private set
    @Volatile var p99FrameMs: Float = 0f
        private set
    @Volatile var sampleCount: Int = 0
        private set
    @Volatile var physicsStepMs: Float = 0f
        private set
    @Volatile var maxOverlap: Float = 0f
        private set
    @Volatile var boundaryPenetration: Float = 0f
        private set
    @Volatile var isSimulationSlowdown: Boolean = false
        private set
    @Volatile var isUsingFboFallback: Boolean = false
        private set

    // Phase 5 volatile telemetry (ASMR Audio + Sandbox + Replay)
    @Volatile var currentAudioEnabled: Boolean = true
        private set
    @Volatile var currentAudioVolume: Float = 0.65f
        private set
    @Volatile var currentSandboxTool: SandboxTool = SandboxTool.SPAWN
        private set
    @Volatile var currentSandboxGravityY: Float = -18f
        private set
    @Volatile var currentSandboxRestitution: Float = 0.78f
        private set
    @Volatile var currentPortalReplication: Int = 1
        private set
    @Volatile var isReplayPaused: Boolean = false
        private set
    @Volatile var currentReplaySpeed: Float = 1.0f
        private set
    @Volatile var currentReplayIndex: Int = 0
        private set
    @Volatile var currentReplayCount: Int = 1
        private set
    @Volatile var currentReplayTimeSec: Float = 0f
        private set

    // Phase 6 volatile telemetry (Recorder, Adaptive Quality Guard & Stress Test)
    @Volatile var autoQualityEnabled: Boolean = true
        private set
    @Volatile var selectedResolutionPreset: VideoResolutionPreset = VideoResolutionPreset.HD_720P
        private set
    @Volatile var isRecording: Boolean = false
        private set
    @Volatile var recordingDurationSec: Float = 0f
        private set
    @Volatile var lastRecordedVideo: RecordedVideoResult? = null
        private set
    @Volatile var recorderStatusMessage: String? = null
        private set
    @Volatile var heapMemoryMb: Float = 0f
        private set
    @Volatile var activeUptimeSec: Float = 0f
        private set

    init {
        configureDefaultParticleTypes()
    }

    private fun configureDefaultParticleTypes() {
        val data = physicsWorld.particleData
        data.setTypeProperties(0, invMass = 1.0f, restitution = 0.78f, friction = 0.04f, collisionMask = 1)
        data.setTypeProperties(1, invMass = 0.85f, restitution = 0.72f, friction = 0.05f, collisionMask = 1)
        data.setTypeProperties(2, invMass = 1.15f, restitution = 0.82f, friction = 0.03f, collisionMask = 1)
        data.setTypeProperties(3, invMass = 0.95f, restitution = 0.75f, friction = 0.04f, collisionMask = 1)
    }

    // --- Lifecycle Hooks for AudioTrack (called from MainActivity) ---

    fun onResumeAudio() {
        audioEngine.isEnabled = currentAudioEnabled
        audioEngine.masterVolume = currentAudioVolume
        audioEngine.resume()
    }

    fun onPauseAudio() {
        audioEngine.pause()
    }

    fun onDestroyAudio() {
        audioEngine.release()
    }

    // --- UI Actions (Main Thread -> GLThread / Audio) ---

    fun setAudioEnabled(enabled: Boolean) {
        currentAudioEnabled = enabled
        audioEngine.isEnabled = enabled
    }

    fun setAudioVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        currentAudioVolume = clamped
        audioEngine.masterVolume = clamped
    }

    fun selectExperience(experience: ExperienceMode) {
        requestedExperience = experience
    }

    fun resetActiveGameplayMode() {
        requestedResetSeq += 1
    }

    fun selectParticleCount(count: Int) {
        val maxAllowed = if (requestedMode == BenchmarkMode.COLLISION) COUNT_30K else MAX_PARTICLES
        requestedParticleCount = count.coerceIn(1, maxAllowed)
    }

    fun selectMode(mode: BenchmarkMode) {
        if (mode == BenchmarkMode.COLLISION && requestedParticleCount > COUNT_30K) {
            requestedParticleCount = COUNT_30K
        }
        requestedMode = mode
    }

    fun selectQuality(quality: QualityTier) {
        autoQualityEnabled = false
        qualityGuard.autoQualityEnabled = false
        qualityGuard.setManualTier(quality)
        requestedQuality = quality
    }

    fun toggleAutoQuality() {
        val next = !autoQualityEnabled
        autoQualityEnabled = next
        qualityGuard.autoQualityEnabled = next
        if (next) {
            qualityGuard.setManualTier(requestedQuality)
        }
    }

    fun cycleResolutionPreset() {
        if (eglRecorder.isRecording) return
        selectedResolutionPreset = if (selectedResolutionPreset == VideoResolutionPreset.HD_720P) {
            VideoResolutionPreset.FHD_1080P
        } else {
            VideoResolutionPreset.HD_720P
        }
    }

    fun toggleRecording(context: Context) {
        if (eglRecorder.isRecording) {
            stopRecordingIfActive(waitForCompletion = true)
        } else {
            lastRecordedVideo = null
            recorderStatusMessage = null
            val started = eglRecorder.startRecording(
                context = context,
                sharedGlContext = sharedEglContext,
                handles = renderer.sharedHandles,
                preset = selectedResolutionPreset
            ) { result, error ->
                isRecording = false
                recordingDurationSec = 0f
                lastRecordedVideo = result
                recorderStatusMessage = error
            }
            isRecording = started
        }
    }

    fun stopRecordingIfActive(waitForCompletion: Boolean = true) {
        eglRecorder.stopRecording(waitForCompletion = waitForCompletion)
        isRecording = eglRecorder.isRecording
    }

    fun dismissExportNotice() {
        lastRecordedVideo = null
        recorderStatusMessage = null
    }

    fun cyclePalette() {
        requestedPalette = requestedPalette.next()
    }

    fun selectSandboxTool(tool: SandboxTool) {
        requestedSandboxTool = tool
        currentSandboxTool = tool
        previewWallActive = false
        isDraggingWall = false
    }

    fun undoSandboxWall() {
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_UNDO_WALL)
    }

    fun clearSandboxWalls() {
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_CLEAR_WALLS)
    }

    fun clearSandboxFields() {
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_CLEAR_FIELDS)
    }

    fun setSandboxGravityY(gravityY: Float) {
        val clamped = gravityY.coerceIn(-40f, 20f)
        currentSandboxGravityY = clamped
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_SET_GRAVITY, value = clamped)
    }

    fun setSandboxRestitution(restitution: Float) {
        val clamped = restitution.coerceIn(0.1f, 0.98f)
        currentSandboxRestitution = clamped
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_SET_RESTITUTION, value = clamped)
    }

    fun cyclePortalReplication() {
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_CYCLE_REPLICATION)
    }

    fun toggleReplayPause() {
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_TOGGLE_PAUSE)
    }

    fun cycleReplaySpeed() {
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_CYCLE_SPEED)
    }

    fun scrubReplayTimeline(index: Int) {
        sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_SCRUB_SNAPSHOT, value = index.toFloat())
    }

    // --- Sandbox Screen-Space Touch Gesture Handlers (Main Thread) ---

    fun onSandboxPointerDown(screenX: Float, screenY: Float) {
        if (currentExperience != ExperienceMode.SANDBOX) return
        val wx = renderer.screenToWorldX(screenX).coerceIn(2f, WORLD_SIZE - 2f)
        val wy = renderer.screenToWorldY(screenY).coerceIn(2f, WORLD_SIZE - 2f)
        prevTouchWorldX = wx
        prevTouchWorldY = wy

        when (requestedSandboxTool) {
            SandboxTool.SPAWN -> {
                sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_EMIT, wx, wy, 0f, -6f)
            }
            SandboxTool.WALL -> {
                dragStartWorldX = wx
                dragStartWorldY = wy
                isDraggingWall = true
                previewWallX1 = wx
                previewWallY1 = wy
                previewWallX2 = wx
                previewWallY2 = wy
                previewWallActive = true
            }
            SandboxTool.BLACK_HOLE -> {
                sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_ADD_WELL, wx, wy, value = 0f)
            }
            SandboxTool.REPULSOR -> {
                sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_ADD_WELL, wx, wy, value = 1f)
            }
            SandboxTool.PORTAL_A_B -> {
                sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_PLACE_PORTAL, wx, wy)
            }
        }
    }

    fun onSandboxPointerMove(screenX: Float, screenY: Float) {
        if (currentExperience != ExperienceMode.SANDBOX) return
        val wx = renderer.screenToWorldX(screenX).coerceIn(2f, WORLD_SIZE - 2f)
        val wy = renderer.screenToWorldY(screenY).coerceIn(2f, WORLD_SIZE - 2f)

        when (requestedSandboxTool) {
            SandboxTool.SPAWN -> {
                val vx = ((wx - prevTouchWorldX) * 18f).coerceIn(-45f, 45f)
                val vy = ((wy - prevTouchWorldY) * 18f).coerceIn(-45f, 45f)
                sandboxCommandQueue.enqueue(SandboxCommandQueue.CMD_EMIT, wx, wy, vx, vy)
            }
            SandboxTool.WALL -> {
                if (isDraggingWall) {
                    previewWallX2 = wx
                    previewWallY2 = wy
                    previewWallActive = true
                }
            }
            else -> Unit
        }
        prevTouchWorldX = wx
        prevTouchWorldY = wy
    }

    fun onSandboxPointerUp(screenX: Float, screenY: Float) {
        if (currentExperience != ExperienceMode.SANDBOX) return
        if (requestedSandboxTool == SandboxTool.WALL && isDraggingWall) {
            val wx = renderer.screenToWorldX(screenX).coerceIn(2f, WORLD_SIZE - 2f)
            val wy = renderer.screenToWorldY(screenY).coerceIn(2f, WORLD_SIZE - 2f)
            sandboxCommandQueue.enqueue(
                SandboxCommandQueue.CMD_ADD_WALL,
                dragStartWorldX,
                dragStartWorldY,
                wx,
                wy
            )
            isDraggingWall = false
            previewWallActive = false
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        renderer.onSurfaceCreated()
        sharedEglContext = EGL14.eglGetCurrentContext()
        lastFrameStartNs = 0L
        uptimeAccumSec = 0.0
        lastHeapSampleNs = 0L

        val glVersion = GLES30.glGetString(GLES30.GL_VERSION) ?: "unknown"
        val glRenderer = GLES30.glGetString(GLES30.GL_RENDERER) ?: "unknown"
        val glVendor = GLES30.glGetString(GLES30.GL_VENDOR) ?: "unknown"
        Log.i(TAG, "GL_VERSION: $glVersion")
        Log.i(TAG, "GL_RENDERER: $glRenderer")
        Log.i(TAG, "GL_VENDOR: $glVendor")
        Log.i(TAG, "GL_EXT_disjoint_timer_query supported: ${renderer.isGpuTimingSupported}")

        isGpuTimingSupported = renderer.isGpuTimingSupported
        appliedQuality = requestedQuality
        qualityGuard.setManualTier(appliedQuality)
        renderer.colorPalette = requestedPalette
        renderer.activeGuideOverlay = guideOverlay
        currentQuality = appliedQuality
        currentPalette = requestedPalette

        applyExperienceOrMode(
            desiredExperience = requestedExperience,
            desiredCount = requestedParticleCount,
            desiredMode = requestedMode,
            resetSeq = requestedResetSeq
        )
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        renderer.onSurfaceChanged(width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val nowNs = System.nanoTime()
        val frameDtSec = if (lastFrameStartNs == 0L) {
            0f
        } else {
            ((nowNs - lastFrameStartNs) / 1_000_000_000f).coerceIn(0f, 0.25f)
        }
        lastFrameStartNs = nowNs
        uptimeAccumSec += frameDtSec.toDouble()
        activeUptimeSec = uptimeAccumSec.toFloat()

        if (lastHeapSampleNs == 0L || nowNs - lastHeapSampleNs >= 500_000_000L) {
            val rt = Runtime.getRuntime()
            heapMemoryMb = (rt.totalMemory() - rt.freeMemory()).toFloat() / (1024f * 1024f)
            lastHeapSampleNs = nowNs
        }

        val desiredExperience = requestedExperience
        val desiredResetSeq = requestedResetSeq
        val desiredCount = requestedParticleCount
        val desiredMode = requestedMode
        val desiredQuality = requestedQuality
        val desiredPalette = requestedPalette

        val experienceChanged = desiredExperience != appliedExperience
        val gameplayResetRequested =
            desiredExperience != ExperienceMode.BENCHMARK && desiredResetSeq != appliedResetSeq

        if (experienceChanged || gameplayResetRequested) {
            applyExperienceOrMode(desiredExperience, desiredCount, desiredMode, desiredResetSeq)
            qualityGuard.setManualTier(appliedQuality)
        } else if (appliedExperience == ExperienceMode.BENCHMARK &&
            (desiredCount != appliedParticleCount || desiredMode != appliedMode)
        ) {
            switchableSolver.useGridSolver = (desiredMode == BenchmarkMode.COLLISION)
            if (desiredCount != appliedParticleCount ||
                desiredMode == BenchmarkMode.COLLISION ||
                appliedMode == BenchmarkMode.COLLISION
            ) {
                populateDeterministicParticles(desiredCount, desiredMode)
            } else if (desiredMode == BenchmarkMode.DYNAMIC) {
                reseedVelocitiesOnly()
            }
            renderer.resetMotionHistory()
            renderer.frameTimeTracker.reset()
            qualityGuard.setManualTier(appliedQuality)
            appliedParticleCount = desiredCount
            appliedMode = desiredMode
            currentParticleCount = desiredCount
            targetParticleCount = desiredCount
            activeParticleCount = physicsWorld.particleData.activeCount
            currentMode = desiredMode
        }

        if (desiredQuality != appliedQuality) {
            renderer.frameTimeTracker.reset()
            appliedQuality = desiredQuality
            currentQuality = desiredQuality
            qualityGuard.setManualTier(desiredQuality)
        }

        if (desiredPalette != currentPalette) {
            renderer.colorPalette = desiredPalette
            currentPalette = desiredPalette
        }

        if (appliedExperience == ExperienceMode.SANDBOX) {
            drainSandboxCommands()
        }

        var simTimeAdvancedSec = 0f
        if (appliedExperience == ExperienceMode.BENCHMARK) {
            if (appliedMode != BenchmarkMode.STATIC && frameDtSec > 0f) {
                val physMetrics = physicsWorld.stepFrame(frameDtSec, benchmarkSimParams)
                simTimeAdvancedSec = (frameDtSec - physMetrics.droppedSimulationTime).coerceAtLeast(0f)
                updatePhysicsTelemetry(physMetrics)
                publishAudioCollisions()
            } else {
                clearPhysicsTelemetry()
            }
        } else if (appliedExperience == ExperienceMode.SANDBOX) {
            val replay = ensureReplayManager()
            if (!replay.isPaused && frameDtSec > 0f) {
                val scaledDt = (frameDtSec * replay.playbackSpeed).coerceAtMost(0.25f)
                val physMetrics = simulationController.update(scaledDt)
                val advancedSec = (scaledDt - physMetrics.droppedSimulationTime).coerceAtLeast(0f)
                simTimeAdvancedSec = advancedSec
                replay.onSimulationAdvanced(advancedSec, physicsWorld)
                updatePhysicsTelemetry(physMetrics)
                publishAudioCollisions()
            } else {
                clearPhysicsTelemetry()
            }
            rebuildSandboxGuideOverlay()
            syncSandboxReplayTelemetry()
        } else {
            if (frameDtSec > 0f) {
                val physMetrics = simulationController.update(frameDtSec)
                simTimeAdvancedSec = (frameDtSec - physMetrics.droppedSimulationTime).coerceAtLeast(0f)
                updatePhysicsTelemetry(physMetrics)
                publishAudioCollisions()
            } else {
                clearPhysicsTelemetry()
            }
        }

        activeParticleCount = physicsWorld.particleData.activeCount
        currentParticleCount = activeParticleCount

        val recActive = eglRecorder.isRecording
        renderer.isSharedContextRecordingActive = recActive

        val snapshot = physicsWorld.getRenderSnapshot()
        val renderMetrics = renderer.renderFrame(snapshot, appliedQuality)

        if (recActive) {
            val exportStepDt = if (appliedExperience == ExperienceMode.BENCHMARK && appliedMode == BenchmarkMode.STATIC) {
                frameDtSec
            } else {
                simTimeAdvancedSec
            }
            if (exportStepDt > 0f) {
                eglRecorder.onSimulationStepAdvanced(exportStepDt)
            }
        }
        isRecording = eglRecorder.isRecording
        recordingDurationSec = eglRecorder.recordedDurationSec

        if (autoQualityEnabled && frameDtSec > 0f && !experienceChanged && !gameplayResetRequested) {
            val guardedTier = qualityGuard.update(renderMetrics.p95FrameMs, renderMetrics.sampleCount, frameDtSec)
            if (guardedTier != appliedQuality) {
                requestedQuality = guardedTier
            }
        }

        currentFps = renderer.frameTimeTracker.currentFps
        cpuSubmitMs = renderMetrics.cpuSubmitMs
        gpuFrameMs = renderMetrics.gpuFrameMs
        isGpuTimingSupported = renderMetrics.isGpuTimingSupported
        p50FrameMs = renderMetrics.p50FrameMs
        p95FrameMs = renderMetrics.p95FrameMs
        p99FrameMs = renderMetrics.p99FrameMs
        sampleCount = renderMetrics.sampleCount
        isUsingFboFallback = renderer.isUsingFboFallback
    }

    private fun updatePhysicsTelemetry(physMetrics: PhysicsMetrics) {
        physicsStepMs = physMetrics.physicsStepMs
        maxOverlap = physMetrics.maxOverlap
        boundaryPenetration = physMetrics.boundaryPenetration
        isSimulationSlowdown = physMetrics.isSimulationSlowdown
    }

    private fun clearPhysicsTelemetry() {
        physicsStepMs = 0f
        maxOverlap = 0f
        boundaryPenetration = 0f
        isSimulationSlowdown = false
    }

    private fun publishAudioCollisions() {
        if (!audioEngine.isEnabled) return
        audioQueue.publishFrom(
            events = physicsWorld.collisionEvents,
            particlePosX = physicsWorld.particleData.posX
        )
    }

    private fun drainSandboxCommands() {
        val count = sandboxCommandQueue.availableCount()
        if (count <= 0) return

        val replay = ensureReplayManager()
        var collidersDirty = false
        for (k in 0 until count) {
            val slot = sandboxCommandQueue.readSlot(k)
            val x1 = sandboxCommandQueue.ax[slot]
            val y1 = sandboxCommandQueue.ay[slot]
            val x2 = sandboxCommandQueue.bx[slot]
            val y2 = sandboxCommandQueue.by[slot]
            val p = sandboxCommandQueue.param[slot]

            when (sandboxCommandQueue.cmdType[slot]) {
                SandboxCommandQueue.CMD_EMIT -> {
                    sandboxMode.emitParticles(physicsWorld, x1, y1, x2, y2, count = 10)
                    replay.recordInputEvent(InputEventLog.EVENT_SPAWN, x1, y1, x2, y2, 10f)
                }
                SandboxCommandQueue.CMD_ADD_WALL -> {
                    if (sandboxMode.addWall(x1, y1, x2, y2)) {
                        collidersDirty = true
                        replay.recordInputEvent(InputEventLog.EVENT_DRAW_WALL, x1, y1, x2, y2)
                    }
                }
                SandboxCommandQueue.CMD_UNDO_WALL -> {
                    if (sandboxMode.undoWall()) {
                        collidersDirty = true
                        replay.recordInputEvent(InputEventLog.EVENT_UNDO_WALL)
                    }
                }
                SandboxCommandQueue.CMD_CLEAR_WALLS -> {
                    sandboxMode.clearWalls()
                    collidersDirty = true
                    replay.recordInputEvent(InputEventLog.EVENT_CLEAR_WALLS)
                }
                SandboxCommandQueue.CMD_ADD_WELL -> {
                    val isRepulsor = p > 0.5f
                    sandboxMode.addWell(x1, y1, isRepulsor)
                    replay.recordInputEvent(InputEventLog.EVENT_ADD_WELL, x1, y1, paramValue = p)
                }
                SandboxCommandQueue.CMD_CLEAR_FIELDS -> {
                    sandboxMode.clearWells()
                    sandboxMode.clearPortals()
                }
                SandboxCommandQueue.CMD_PLACE_PORTAL -> {
                    sandboxMode.placeNextPortal(x1, y1)
                    replay.recordInputEvent(InputEventLog.EVENT_SET_PORTAL, x1, y1)
                }
                SandboxCommandQueue.CMD_SET_GRAVITY -> {
                    if (activeSandboxGravityY != p) {
                        activeSandboxGravityY = p
                        sandboxSimParams = SimulationParams(
                            gravityX = 0f,
                            gravityY = p,
                            fixedDt = PhysicsWorld.FIXED_DT,
                            maxSubstepsPerFrame = 3,
                            maxAccumulator = 0.05f,
                            collisionBudgetPerStep = 180_000,
                            densityThreshold = 0.85f
                        )
                        simulationController.simulationParams = sandboxSimParams
                        replay.recordInputEvent(InputEventLog.EVENT_PARAM_CHANGE, paramValue = p)
                    }
                }
                SandboxCommandQueue.CMD_SET_RESTITUTION -> {
                    sandboxMode.updateRestitution(p, physicsWorld)
                    replay.recordInputEvent(InputEventLog.EVENT_PARAM_CHANGE, paramValue = p)
                }
                SandboxCommandQueue.CMD_CYCLE_REPLICATION -> {
                    val nextRep = (sandboxMode.portalReplicationFactor % 3) + 1
                    sandboxMode.portalReplicationFactor = nextRep
                    currentPortalReplication = nextRep
                }
                SandboxCommandQueue.CMD_TOGGLE_PAUSE -> {
                    replay.isPaused = !replay.isPaused
                }
                SandboxCommandQueue.CMD_CYCLE_SPEED -> {
                    replay.cyclePlaybackSpeed()
                }
                SandboxCommandQueue.CMD_SCRUB_SNAPSHOT -> {
                    val targetIdx = p.toInt()
                    replay.isPaused = true
                    if (replay.scrubToIndex(targetIdx, physicsWorld)) {
                        physicsWorld.colliders.clear()
                        sandboxMode.buildColliders(physicsWorld.colliders)
                        sandboxMode.updateRestitution(sandboxMode.restitution, physicsWorld)
                    }
                }
            }
        }
        sandboxCommandQueue.consume(count)

        if (collidersDirty) {
            physicsWorld.colliders.clear()
            sandboxMode.buildColliders(physicsWorld.colliders)
        }
    }

    private fun rebuildSandboxGuideOverlay() {
        guideOverlay.clear()

        // Gravity wells & repulsors
        for (w in 0 until sandboxMode.wellCount) {
            val isRepulsor = sandboxMode.wellIsRepulsor[w]
            if (isRepulsor) {
                guideOverlay.addRing(sandboxMode.wellX[w], sandboxMode.wellY[w], 4.2f, 1.0f, 0.72f, 0.12f, 0.92f)
                guideOverlay.addRing(sandboxMode.wellX[w], sandboxMode.wellY[w], 2.1f, 1.0f, 0.88f, 0.45f, 0.85f)
            } else {
                guideOverlay.addRing(sandboxMode.wellX[w], sandboxMode.wellY[w], 4.5f, 0.72f, 0.28f, 1.0f, 0.92f)
                guideOverlay.addRing(sandboxMode.wellX[w], sandboxMode.wellY[w], 2.0f, 0.92f, 0.65f, 1.0f, 0.88f)
            }
        }

        // Portal Pair A -> B
        val pRad = sandboxMode.portalRadius
        if (sandboxMode.hasPortalA) {
            guideOverlay.addRing(sandboxMode.portalAX, sandboxMode.portalAY, pRad, 0.05f, 0.92f, 1.0f, 0.95f)
            guideOverlay.addRing(sandboxMode.portalAX, sandboxMode.portalAY, pRad * 0.6f, 0.55f, 0.98f, 1.0f, 0.85f)
        }
        if (sandboxMode.hasPortalB) {
            guideOverlay.addRing(sandboxMode.portalBX, sandboxMode.portalBY, pRad, 0.98f, 0.25f, 0.82f, 0.95f)
            guideOverlay.addRing(sandboxMode.portalBX, sandboxMode.portalBY, pRad * 0.6f, 1.0f, 0.65f, 0.92f, 0.85f)
        }
        if (sandboxMode.hasPortalA && sandboxMode.hasPortalB) {
            guideOverlay.addLine(
                sandboxMode.portalAX, sandboxMode.portalAY,
                sandboxMode.portalBX, sandboxMode.portalBY,
                0.55f, 0.68f, 1.0f, 0.35f
            )
        }

        // Active wall stroke preview
        if (previewWallActive) {
            guideOverlay.addLine(
                previewWallX1, previewWallY1,
                previewWallX2, previewWallY2,
                0.35f, 0.95f, 1.0f, 0.90f
            )
        }
    }

    private fun syncSandboxReplayTelemetry() {
        val replay = replayManagerField
        if (replay != null) {
            isReplayPaused = replay.isPaused
            currentReplaySpeed = replay.playbackSpeed
            currentReplayIndex = replay.activeTimelineIndex
            currentReplayCount = replay.capturedCount
            currentReplayTimeSec = replay.simTimeSec
        }
        currentSandboxRestitution = sandboxMode.restitution
        currentPortalReplication = sandboxMode.portalReplicationFactor
    }

    private fun applyExperienceOrMode(
        desiredExperience: ExperienceMode,
        desiredCount: Int,
        desiredMode: BenchmarkMode,
        resetSeq: Int
    ) {
        guideOverlay.clear()
        sandboxCommandQueue.clear()
        previewWallActive = false
        isDraggingWall = false
        audioQueue.clear()

        if (desiredExperience == ExperienceMode.BENCHMARK) {
            simulationController.setMode(null)
            configureDefaultParticleTypes()
            switchableSolver.useGridSolver = (desiredMode == BenchmarkMode.COLLISION)
            populateDeterministicParticles(desiredCount, desiredMode)
            appliedParticleCount = desiredCount
            appliedMode = desiredMode
            currentMode = desiredMode
            targetParticleCount = desiredCount
        } else {
            switchableSolver.useGridSolver = true
            val modeInstance: IGameplayMode
            val modeTarget: Int
            when (desiredExperience) {
                ExperienceMode.IRIS -> {
                    simulationController.simulationParams = zeroGravityParams
                    modeInstance = irisMode
                    modeTarget = irisMode.maxTotalParticles
                }
                ExperienceMode.SWEEPING -> {
                    simulationController.simulationParams = sweepingParams
                    modeInstance = sweepingMode
                    modeTarget = sweepingMode.destructionThreshold
                }
                ExperienceMode.HYDRAULIC -> {
                    simulationController.simulationParams = zeroGravityParams
                    modeInstance = hydraulicMode
                    modeTarget = hydraulicMode.particleCount
                }
                ExperienceMode.SANDBOX -> {
                    activeSandboxGravityY = -18f
                    sandboxSimParams = SimulationParams(
                        gravityX = 0f,
                        gravityY = activeSandboxGravityY,
                        fixedDt = PhysicsWorld.FIXED_DT,
                        maxSubstepsPerFrame = 3,
                        maxAccumulator = 0.05f,
                        collisionBudgetPerStep = 180_000,
                        densityThreshold = 0.85f
                    )
                    simulationController.simulationParams = sandboxSimParams
                    modeInstance = sandboxMode
                    modeTarget = sandboxMode.maxParticlesBudget
                }
                ExperienceMode.BENCHMARK -> return
            }
            simulationController.setMode(modeInstance)
            targetParticleCount = modeTarget

            if (desiredExperience == ExperienceMode.SANDBOX) {
                ensureReplayManager().reset(physicsWorld)
                currentSandboxGravityY = activeSandboxGravityY
                currentSandboxRestitution = sandboxMode.restitution
                currentPortalReplication = sandboxMode.portalReplicationFactor
                syncSandboxReplayTelemetry()
            }
        }

        renderer.activeColliders = physicsWorld.colliders
        renderer.activeGuideOverlay = guideOverlay
        renderer.resetMotionHistory()
        renderer.frameTimeTracker.reset()
        appliedExperience = desiredExperience
        appliedResetSeq = resetSeq
        currentExperience = desiredExperience
        activeParticleCount = physicsWorld.particleData.activeCount
        currentParticleCount = activeParticleCount
    }

    private fun populateDeterministicParticles(count: Int, mode: BenchmarkMode) {
        physicsWorld.reset()

        val c = physicsWorld.colliders
        c.addCollider(ColliderBuffer.TYPE_LINE, 0f, 0f, 0f, WORLD_SIZE, priorityBoundary = true)
        c.addCollider(ColliderBuffer.TYPE_LINE, WORLD_SIZE, 0f, WORLD_SIZE, WORLD_SIZE, priorityBoundary = true)
        c.addCollider(ColliderBuffer.TYPE_LINE, 0f, 0f, WORLD_SIZE, 0f, priorityBoundary = true)
        c.addCollider(ColliderBuffer.TYPE_LINE, 0f, WORLD_SIZE, WORLD_SIZE, WORLD_SIZE, priorityBoundary = true)

        val data = physicsWorld.particleData
        val basePhysical = ParticleData.FLAG_ACTIVE.toInt() or ParticleData.FLAG_PHYSICAL.toInt()
        val glowFlag = (basePhysical or ParticleData.FLAG_GLOW.toInt()).toByte()
        val standardFlag = basePhysical.toByte()

        if (mode == BenchmarkMode.COLLISION) {
            val cols = sqrt(count.toFloat()).toInt().coerceAtLeast(1)
            val rows = (count + cols - 1) / cols
            val r = if (count <= COUNT_10K) 0.28f else 0.19f
            for (i in 0 until count) {
                val idx = data.allocateParticle()
                if (idx < 0) break
                val col = i % cols
                val row = i / cols
                val px = 2f + (col + 0.5f) / cols.toFloat() * (WORLD_SIZE - 4f)
                val py = 8f + (row + 0.5f) / rows.toFloat() * (WORLD_SIZE - 10f)
                val vx = ((i % 13) - 6) * 2.2f
                val vy = ((i % 7) - 3) * 1.4f

                data.posX[idx] = px
                data.posY[idx] = py
                data.renderPosX[idx] = px
                data.renderPosY[idx] = py
                data.velX[idx] = vx
                data.velY[idx] = vy
                data.radius[idx] = r
                data.particleType[idx] = (i % TYPE_COUNT).toByte()
                data.colorPacked[idx] = PALETTE[i % PALETTE.size]
                data.flags[idx] = if (i % 5 == 0) glowFlag else standardFlag
            }
            return
        }

        val center = WORLD_SIZE * 0.5f
        val maxSpan = WORLD_SIZE * 0.44f
        val goldenAngle = 2.3999632f

        for (i in 0 until count) {
            val idx = data.allocateParticle()
            if (idx < 0) break

            val norm = (i + 0.5f) / count.toFloat()
            val radial = sqrt(norm) * maxSpan
            val theta = i * goldenAngle

            val px = (center + cos(theta) * radial).coerceIn(1f, WORLD_SIZE - 1f)
            val py = (center + sin(theta) * radial).coerceIn(1f, WORLD_SIZE - 1f)

            val particleRadius = when {
                count <= COUNT_10K -> 0.44f - 0.14f * norm
                count <= COUNT_30K -> 0.30f - 0.10f * norm
                else -> 0.24f - 0.08f * norm
            }

            val speed = 14f + 22f * ((i * 37 % 100) / 100f)
            val vx = -sin(theta) * speed
            val vy = cos(theta) * speed

            data.posX[idx] = px
            data.posY[idx] = py
            data.renderPosX[idx] = px
            data.renderPosY[idx] = py
            data.velX[idx] = vx
            data.velY[idx] = vy
            data.radius[idx] = particleRadius
            data.particleType[idx] = (i % TYPE_COUNT).toByte()
            data.colorPacked[idx] = PALETTE[i % PALETTE.size]
            data.flags[idx] = if (i % 5 == 0) glowFlag else standardFlag
        }
    }

    private fun reseedVelocitiesOnly() {
        val data = physicsWorld.particleData
        val count = data.highWaterCount
        val goldenAngle = 2.3999632f
        val activeBit = ParticleData.FLAG_ACTIVE.toInt()
        for (i in 0 until count) {
            if ((data.flags[i].toInt() and activeBit) == 0) continue
            val theta = i * goldenAngle
            val speed = 16f + 24f * ((i * 53 % 100) / 100f)
            data.velX[i] = -sin(theta) * speed
            data.velY[i] = cos(theta) * speed
        }
    }

    companion object {
        private const val TAG = "ParticleLabGLES3"
        const val COUNT_10K = 10_000
        const val COUNT_30K = 30_000
        const val COUNT_50K = 50_000
        private const val MAX_PARTICLES = COUNT_50K
        private const val MAX_COLLIDERS = 64
        private const val TYPE_COUNT = 4
        private const val WORLD_SIZE = 100f

        private val PALETTE = intArrayOf(
            0xFF00E5FF.toInt(),
            0xFF38BDF8.toInt(),
            0xFF818CF8.toInt(),
            0xFFC084FC.toInt(),
            0xFF2DD4BF.toInt()
        )
    }
}
