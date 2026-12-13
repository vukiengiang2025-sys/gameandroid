package com.example

import android.content.Intent
import android.opengl.GLSurfaceView
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.benchmark.BenchmarkHudOverlay
import com.example.benchmark.BenchmarkHudSnapshot
import com.example.benchmark.ExperienceMode
import com.example.benchmark.HiddenHudToggleButton
import com.example.benchmark.ParticleBenchmarkHarness
import com.example.benchmark.RecordedVideoBanner
import com.example.benchmark.SandboxBottomDock
import com.example.benchmark.SandboxTouchHintOverlay
import com.example.features.recorder.RecordedVideoResult
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private var harnessRef: ParticleBenchmarkHarness? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MyApplicationTheme {
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current

                val harness = remember {
                    ParticleBenchmarkHarness().also { harnessRef = it }
                }
                val glSurfaceView = remember {
                    GLSurfaceView(context).apply {
                        setEGLContextClientVersion(3)
                        preserveEGLContextOnPause = true
                        setRenderer(harness)
                        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    }
                }

                var hudState by remember { mutableStateOf(BenchmarkHudSnapshot()) }
                var isHudHidden by remember { mutableStateOf(false) }
                var isSettingsExpanded by remember { mutableStateOf(false) }
                var showSandboxTouchHint by remember { mutableStateOf(false) }

                val isSandbox = hudState.experience == ExperienceMode.SANDBOX

                // Show non-blocking touch/swipe Lottie hint for the first 3s when entering Sandbox.
                LaunchedEffect(isSandbox) {
                    if (isSandbox) {
                        showSandboxTouchHint = true
                        delay(3000L)
                        showSandboxTouchHint = false
                    } else {
                        showSandboxTouchHint = false
                    }
                }

                // Poll volatile telemetry at ~6Hz on the main thread so GLThread stays allocation-free.
                LaunchedEffect(harness) {
                    while (true) {
                        delay(160L)
                        hudState = BenchmarkHudSnapshot(
                            experience = harness.currentExperience,
                            particleCount = harness.requestedParticleCount,
                            activeParticleCount = harness.activeParticleCount,
                            targetParticleCount = harness.targetParticleCount,
                            mode = harness.currentMode,
                            quality = harness.currentQuality,
                            palette = harness.currentPalette,
                            fps = harness.currentFps,
                            cpuSubmitMs = harness.cpuSubmitMs,
                            gpuFrameMs = harness.gpuFrameMs,
                            isGpuTimingSupported = harness.isGpuTimingSupported,
                            p50FrameMs = harness.p50FrameMs,
                            p95FrameMs = harness.p95FrameMs,
                            p99FrameMs = harness.p99FrameMs,
                            sampleCount = harness.sampleCount,
                            physicsStepMs = harness.physicsStepMs,
                            maxOverlap = harness.maxOverlap,
                            boundaryPenetration = harness.boundaryPenetration,
                            isSimulationSlowdown = harness.isSimulationSlowdown,
                            isUsingFboFallback = harness.isUsingFboFallback,
                            audioEnabled = harness.currentAudioEnabled,
                            audioVolume = harness.currentAudioVolume,
                            sandboxTool = harness.currentSandboxTool,
                            sandboxGravityY = harness.currentSandboxGravityY,
                            sandboxRestitution = harness.currentSandboxRestitution,
                            portalReplication = harness.currentPortalReplication,
                            isReplayPaused = harness.isReplayPaused,
                            replaySpeed = harness.currentReplaySpeed,
                            replayIndex = harness.currentReplayIndex,
                            replayCount = harness.currentReplayCount,
                            replayTimeSec = harness.currentReplayTimeSec,
                            autoQualityEnabled = harness.autoQualityEnabled,
                            isRecording = harness.isRecording,
                            recordingDurationSec = harness.recordingDurationSec,
                            resolutionPreset = harness.selectedResolutionPreset,
                            heapMemoryMb = harness.heapMemoryMb,
                            activeUptimeSec = harness.activeUptimeSec,
                            lastRecordedVideo = harness.lastRecordedVideo,
                            recorderErrorMessage = harness.recorderStatusMessage
                        )
                    }
                }

                DisposableEffect(lifecycleOwner, glSurfaceView, harness) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_RESUME -> {
                                glSurfaceView.onResume()
                                harness.onResumeAudio()
                            }
                            Lifecycle.Event.ON_PAUSE -> {
                                harness.stopRecordingIfActive(waitForCompletion = true)
                                harness.onPauseAudio()
                                glSurfaceView.onPause()
                            }
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                        harness.stopRecordingIfActive(waitForCompletion = true)
                        harness.onDestroyAudio()
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    ParticleGlCanvas(
                        glSurfaceView = glSurfaceView,
                        isSandbox = isSandbox,
                        harness = harness,
                        onFirstTouchDown = { showSandboxTouchHint = false }
                    )

                    // Zen Mode subtle corner restore button
                    AnimatedVisibility(
                        visible = isHudHidden,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        HiddenHudToggleButton(
                            isRecording = hudState.isRecording,
                            recordingDurationSec = hudState.recordingDurationSec,
                            onShowHud = { isHudHidden = false }
                        )
                    }

                    // Compact Glassmorphic Top HUD + Expandable Settings Drawer
                    AnimatedVisibility(
                        visible = !isHudHidden,
                        enter = fadeIn() + slideInVertically { -it / 2 },
                        exit = fadeOut() + slideOutVertically { -it / 2 },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        BenchmarkHudOverlay(
                            state = hudState,
                            isSettingsExpanded = isSettingsExpanded,
                            isHudHidden = isHudHidden,
                            onToggleSettings = { isSettingsExpanded = !isSettingsExpanded },
                            onSelectExperience = { exp -> harness.selectExperience(exp) },
                            onResetMode = { harness.resetActiveGameplayMode() },
                            onSelectParticleCount = { count -> harness.selectParticleCount(count) },
                            onSelectMode = { mode -> harness.selectMode(mode) },
                            onSelectQuality = { quality -> harness.selectQuality(quality) },
                            onToggleAutoQuality = { harness.toggleAutoQuality() },
                            onCyclePalette = { harness.cyclePalette() },
                            onToggleAudio = { harness.setAudioEnabled(!hudState.audioEnabled) },
                            onAudioVolumeChange = { vol -> harness.setAudioVolume(vol) },
                            onToggleRecording = { harness.toggleRecording(context) },
                            onCycleResolutionPreset = { harness.cycleResolutionPreset() },
                            onToggleHideHud = {
                                isSettingsExpanded = false
                                isHudHidden = true
                            }
                        )
                    }

                    // Non-blocking 3-second Sandbox touch/swipe Lottie onboarding hint
                    AnimatedVisibility(
                        visible = isSandbox && !isHudHidden && showSandboxTouchHint,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.Center)
                    ) {
                        SandboxTouchHintOverlay()
                    }

                    // Fluid Glassmorphic Sandbox Bottom Dock
                    AnimatedVisibility(
                        visible = !isHudHidden && isSandbox,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        SandboxBottomDock(
                            state = hudState,
                            onSelectTool = { tool -> harness.selectSandboxTool(tool) },
                            onUndoWall = { harness.undoSandboxWall() },
                            onClearWalls = { harness.clearSandboxWalls() },
                            onClearFields = { harness.clearSandboxFields() },
                            onCyclePortalReplication = { harness.cyclePortalReplication() },
                            onResetMode = { harness.resetActiveGameplayMode() },
                            onGravityChange = { g -> harness.setSandboxGravityY(g) },
                            onRestitutionChange = { r -> harness.setSandboxRestitution(r) },
                            onToggleReplayPause = { harness.toggleReplayPause() },
                            onCycleReplaySpeed = { harness.cycleReplaySpeed() },
                            onScrubTimeline = { idx -> harness.scrubReplayTimeline(idx) }
                        )
                    }

                    // MP4 Export Success Notification Banner with Lottie Celebration
                    val hasExportNotice = !isHudHidden &&
                        (hudState.lastRecordedVideo != null || hudState.recorderErrorMessage != null)
                    AnimatedVisibility(
                        visible = hasExportNotice,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                        modifier = Modifier
                            .align(if (isSandbox) Alignment.Center else Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        RecordedVideoBanner(
                            video = hudState.lastRecordedVideo,
                            errorMessage = hudState.recorderErrorMessage,
                            onShare = { video -> launchShareMp4(video) },
                            onOpen = { video -> launchViewMp4(video) },
                            onDismiss = { harness.dismissExportNotice() }
                        )
                    }
                }
            }
        }
    }

    private fun launchShareMp4(video: RecordedVideoResult) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, video.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, getString(R.string.hud_share_video_chooser)))
    }

    private fun launchViewMp4(video: RecordedVideoResult) {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(video.uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(viewIntent) }
    }

    override fun onDestroy() {
        harnessRef?.stopRecordingIfActive(waitForCompletion = true)
        harnessRef?.onDestroyAudio()
        harnessRef = null
        super.onDestroy()
    }
}

@androidx.compose.runtime.Composable
private fun ParticleGlCanvas(
    glSurfaceView: GLSurfaceView,
    isSandbox: Boolean,
    harness: ParticleBenchmarkHarness,
    onFirstTouchDown: () -> Unit
) {
    AndroidView(
        factory = { glSurfaceView },
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(isSandbox, harness) {
                if (!isSandbox) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    onFirstTouchDown()
                    var lastX = down.position.x
                    var lastY = down.position.y
                    harness.onSandboxPointerDown(lastX, lastY)
                    down.consume()

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change != null && change.pressed) {
                            lastX = change.position.x
                            lastY = change.position.y
                            harness.onSandboxPointerMove(lastX, lastY)
                            change.consume()
                        } else {
                            val upX = change?.position?.x ?: lastX
                            val upY = change?.position?.y ?: lastY
                            harness.onSandboxPointerUp(upX, upY)
                            change?.consume()
                            break
                        }
                    }
                }
            }
    )
}
