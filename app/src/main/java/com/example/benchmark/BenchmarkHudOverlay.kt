package com.example.benchmark

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import com.example.R
import com.example.core.physics.QualityTier
import com.example.core.rendering.ColorPalette
import com.example.features.recorder.RecordedVideoResult
import com.example.features.recorder.VideoResolutionPreset
import com.example.features.sandbox.SandboxTool
import com.example.ui.theme.AmberSlowdown
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.GlassMetricBadge
import com.example.ui.theme.GlassPillButton
import com.example.ui.theme.GlassSurface
import com.example.ui.theme.GlowingTrackSlider
import com.example.ui.theme.IndigoOrbit
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MagentaGlow
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.SlidingPillTabRow
import com.example.ui.theme.TealAccent
import java.util.Locale
import kotlin.math.roundToInt

data class BenchmarkHudSnapshot(
    val experience: ExperienceMode = ExperienceMode.BENCHMARK,
    val particleCount: Int = ParticleBenchmarkHarness.COUNT_10K,
    val activeParticleCount: Int = ParticleBenchmarkHarness.COUNT_10K,
    val targetParticleCount: Int = ParticleBenchmarkHarness.COUNT_10K,
    val mode: BenchmarkMode = BenchmarkMode.STATIC,
    val quality: QualityTier = QualityTier.HIGH,
    val palette: ColorPalette = ColorPalette.NEON_CYAN_MAGENTA,
    val fps: Float = 0f,
    val cpuSubmitMs: Float = 0f,
    val gpuFrameMs: Float = -1f,
    val isGpuTimingSupported: Boolean = false,
    val p50FrameMs: Float = 0f,
    val p95FrameMs: Float = 0f,
    val p99FrameMs: Float = 0f,
    val sampleCount: Int = 0,
    val physicsStepMs: Float = 0f,
    val maxOverlap: Float = 0f,
    val boundaryPenetration: Float = 0f,
    val isSimulationSlowdown: Boolean = false,
    val isUsingFboFallback: Boolean = false,
    // Phase 5 telemetry
    val audioEnabled: Boolean = true,
    val audioVolume: Float = 0.65f,
    val sandboxTool: SandboxTool = SandboxTool.SPAWN,
    val sandboxGravityY: Float = -18f,
    val sandboxRestitution: Float = 0.78f,
    val portalReplication: Int = 1,
    val isReplayPaused: Boolean = false,
    val replaySpeed: Float = 1.0f,
    val replayIndex: Int = 0,
    val replayCount: Int = 1,
    val replayTimeSec: Float = 0f,
    // Phase 6 telemetry
    val autoQualityEnabled: Boolean = true,
    val isRecording: Boolean = false,
    val recordingDurationSec: Float = 0f,
    val resolutionPreset: VideoResolutionPreset = VideoResolutionPreset.HD_720P,
    val heapMemoryMb: Float = 0f,
    val activeUptimeSec: Float = 0f,
    val lastRecordedVideo: RecordedVideoResult? = null,
    val recorderErrorMessage: String? = null
)

@Composable
fun BenchmarkHudOverlay(
    state: BenchmarkHudSnapshot,
    isSettingsExpanded: Boolean,
    isHudHidden: Boolean,
    onToggleSettings: () -> Unit,
    onSelectExperience: (ExperienceMode) -> Unit,
    onResetMode: () -> Unit,
    onSelectParticleCount: (Int) -> Unit,
    onSelectMode: (BenchmarkMode) -> Unit,
    onSelectQuality: (QualityTier) -> Unit,
    onToggleAutoQuality: () -> Unit,
    onCyclePalette: () -> Unit,
    onToggleAudio: () -> Unit,
    onAudioVolumeChange: (Float) -> Unit,
    onToggleRecording: () -> Unit,
    onCycleResolutionPreset: () -> Unit,
    onToggleHideHud: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isCollisionMode = state.mode == BenchmarkMode.COLLISION
    val isSandbox = state.experience == ExperienceMode.SANDBOX

    val audioWaveComposition by rememberLottieComposition(
        LottieCompositionSpec.RawRes(R.raw.lottie_audio_wave)
    )

    val gearRotation by animateFloatAsState(
        targetValue = if (isSettingsExpanded) 45f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "gear_rotation"
    )

    val paletteLabel = when (state.palette) {
        ColorPalette.NEON_CYAN_MAGENTA -> stringResource(R.string.hud_palette_neon)
        ColorPalette.SOLAR_FIRE -> stringResource(R.string.hud_palette_solar)
        ColorPalette.PASTEL -> stringResource(R.string.hud_palette_pastel)
        ColorPalette.VELOCITY_HEATMAP -> stringResource(R.string.hud_palette_heat)
    }

    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        isAlert = state.isRecording
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Compact Header: Telemetry Badges + ASMR Wave + Pulsing REC + Settings + Hide UI
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassMetricBadge(
                        label = stringResource(R.string.hud_label_fps_short),
                        value = String.format(Locale.US, "%.0f", state.fps),
                        accent = CyanPulse
                    )
                    GlassMetricBadge(
                        label = stringResource(R.string.hud_label_particles_short),
                        value = formatCompactParticles(state.activeParticleCount),
                        accent = IndigoOrbit,
                        modifier = Modifier.testTag("txt_particle_counter")
                    )
                    GlassMetricBadge(
                        label = stringResource(R.string.hud_label_uptime_short),
                        value = formatDurationMmSs(state.activeUptimeSec),
                        accent = TealAccent,
                        modifier = Modifier.testTag("txt_uptime")
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val asmrDesc = stringResource(R.string.hud_cd_asmr_toggle)
                    IconButton(
                        onClick = onToggleAudio,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("btn_asmr_toggle")
                            .semantics { contentDescription = asmrDesc }
                    ) {
                        if (state.audioEnabled) {
                            LottieAnimation(
                                composition = audioWaveComposition,
                                iterations = LottieConstants.IterateForever,
                                isPlaying = !isHudHidden && state.audioEnabled,
                                modifier = Modifier.size(24.dp)
                            )
                        } else {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_volume_off),
                                contentDescription = asmrDesc,
                                tint = InkSecondary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    GlassPillButton(
                        label = if (state.isRecording) {
                            formatDurationMmSs(state.recordingDurationSec)
                        } else {
                            stringResource(R.string.hud_record_short)
                        },
                        selected = state.isRecording,
                        enabled = true,
                        isAlert = state.isRecording,
                        pulseGlow = state.isRecording && !isHudHidden,
                        contentDesc = stringResource(R.string.hud_cd_record_mp4),
                        onClick = onToggleRecording,
                        leadingContent = {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (state.isRecording) RecordCrimson else RecordCrimson.copy(alpha = 0.72f))
                            )
                        },
                        modifier = Modifier
                            .widthIn(min = 66.dp)
                            .testTag("btn_record_mp4")
                    )

                    val settingsDesc = stringResource(R.string.hud_cd_settings)
                    IconButton(
                        onClick = onToggleSettings,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("btn_toggle_settings")
                            .semantics { contentDescription = settingsDesc }
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_settings),
                            contentDescription = settingsDesc,
                            tint = if (isSettingsExpanded) CyanPulse else InkSecondary,
                            modifier = Modifier
                                .size(20.dp)
                                .graphicsLayer { rotationZ = gearRotation }
                        )
                    }

                    val hideDesc = stringResource(R.string.hud_hide_ui)
                    IconButton(
                        onClick = onToggleHideHud,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("btn_toggle_hud")
                            .semantics { contentDescription = hideDesc }
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_visibility_off),
                            contentDescription = hideDesc,
                            tint = InkSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Sliding Spring Capsule Mode Switcher
            val benchLabel = stringResource(R.string.hud_exp_benchmark)
            val irisLabel = stringResource(R.string.hud_exp_iris)
            val sweepLabel = stringResource(R.string.hud_exp_sweeping)
            val pressLabel = stringResource(R.string.hud_exp_hydraulic)
            val sandLabel = stringResource(R.string.hud_exp_sandbox)

            SlidingPillTabRow(
                tabs = listOf(benchLabel, irisLabel, sweepLabel, pressLabel, sandLabel),
                selectedIndex = state.experience.ordinal,
                onTabSelected = { idx ->
                    onSelectExperience(ExperienceMode.entries[idx])
                },
                testTags = listOf(
                    "btn_exp_benchmark",
                    "btn_exp_iris",
                    "btn_exp_sweeping",
                    "btn_exp_hydraulic",
                    "btn_exp_sandbox"
                ),
                contentDescriptions = listOf(
                    stringResource(R.string.hud_cd_experience, benchLabel),
                    stringResource(R.string.hud_cd_experience, irisLabel),
                    stringResource(R.string.hud_cd_experience, sweepLabel),
                    stringResource(R.string.hud_cd_experience, pressLabel),
                    stringResource(R.string.hud_cd_experience, sandLabel)
                )
            )

            // Expandable Technical Settings & Diagnostics Drawer
            AnimatedVisibility(
                visible = isSettingsExpanded,
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ) + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f)
                    )

                    if (state.isUsingFboFallback || state.isSimulationSlowdown) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (state.isUsingFboFallback) {
                                StatusBadge(
                                    text = stringResource(R.string.hud_fbo_fallback_badge),
                                    modifier = Modifier.testTag("badge_fbo_fallback")
                                )
                            }
                            if (state.isSimulationSlowdown) {
                                StatusBadge(
                                    text = stringResource(R.string.hud_slowdown_badge),
                                    modifier = Modifier.testTag("badge_slowdown")
                                )
                            }
                        }
                    }

                    if (state.experience == ExperienceMode.BENCHMARK) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            GlassPillButton(
                                label = stringResource(R.string.hud_count_10k),
                                selected = state.particleCount == ParticleBenchmarkHarness.COUNT_10K,
                                enabled = true,
                                contentDesc = stringResource(R.string.hud_cd_particle_count, "10000"),
                                onClick = { onSelectParticleCount(ParticleBenchmarkHarness.COUNT_10K) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_count_10k")
                            )
                            GlassPillButton(
                                label = stringResource(R.string.hud_count_30k),
                                selected = state.particleCount == ParticleBenchmarkHarness.COUNT_30K,
                                enabled = true,
                                contentDesc = stringResource(R.string.hud_cd_particle_count, "30000"),
                                onClick = { onSelectParticleCount(ParticleBenchmarkHarness.COUNT_30K) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_count_30k")
                            )
                            GlassPillButton(
                                label = stringResource(R.string.hud_count_50k),
                                selected = state.particleCount == ParticleBenchmarkHarness.COUNT_50K,
                                enabled = !isCollisionMode,
                                contentDesc = stringResource(R.string.hud_cd_particle_count, "50000"),
                                onClick = { onSelectParticleCount(ParticleBenchmarkHarness.COUNT_50K) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_count_50k")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val staticLabel = stringResource(R.string.hud_mode_static)
                            val dynamicLabel = stringResource(R.string.hud_mode_dynamic)
                            val collisionLabel = stringResource(R.string.hud_mode_collision)

                            GlassPillButton(
                                label = staticLabel,
                                selected = state.mode == BenchmarkMode.STATIC,
                                enabled = true,
                                contentDesc = stringResource(R.string.hud_cd_simulation_mode, staticLabel),
                                onClick = { onSelectMode(BenchmarkMode.STATIC) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_mode_static")
                            )
                            GlassPillButton(
                                label = dynamicLabel,
                                selected = state.mode == BenchmarkMode.DYNAMIC,
                                enabled = true,
                                contentDesc = stringResource(R.string.hud_cd_simulation_mode, dynamicLabel),
                                onClick = { onSelectMode(BenchmarkMode.DYNAMIC) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_mode_dynamic")
                            )
                            GlassPillButton(
                                label = collisionLabel,
                                selected = state.mode == BenchmarkMode.COLLISION,
                                enabled = true,
                                contentDesc = stringResource(R.string.hud_cd_simulation_mode, collisionLabel),
                                onClick = { onSelectMode(BenchmarkMode.COLLISION) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_mode_collision")
                            )
                        }
                    } else if (!isSandbox) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassPillButton(
                                label = stringResource(R.string.hud_reset_mode),
                                selected = false,
                                enabled = true,
                                contentDesc = stringResource(R.string.hud_cd_reset_mode),
                                onClick = onResetMode,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_reset_mode")
                            )
                            MetricCell(
                                label = stringResource(R.string.hud_label_particles),
                                value = "${state.activeParticleCount} / ${state.targetParticleCount}",
                                modifier = Modifier.weight(1.35f)
                            )
                        }
                    }

                    // Quality, Auto Guard & Palette Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val lowLabel = stringResource(R.string.hud_quality_low)
                        val medLabel = stringResource(R.string.hud_quality_medium)
                        val highLabel = stringResource(R.string.hud_quality_high)
                        val autoLabel = stringResource(R.string.hud_auto_quality)

                        GlassPillButton(
                            label = lowLabel,
                            selected = state.quality == QualityTier.LOW,
                            enabled = true,
                            contentDesc = stringResource(R.string.hud_cd_quality, lowLabel),
                            onClick = { onSelectQuality(QualityTier.LOW) },
                            modifier = Modifier
                                .weight(0.85f)
                                .testTag("btn_quality_low")
                        )
                        GlassPillButton(
                            label = medLabel,
                            selected = state.quality == QualityTier.MEDIUM,
                            enabled = true,
                            contentDesc = stringResource(R.string.hud_cd_quality, medLabel),
                            onClick = { onSelectQuality(QualityTier.MEDIUM) },
                            modifier = Modifier
                                .weight(0.85f)
                                .testTag("btn_quality_medium")
                        )
                        GlassPillButton(
                            label = highLabel,
                            selected = state.quality == QualityTier.HIGH,
                            enabled = true,
                            contentDesc = stringResource(R.string.hud_cd_quality, highLabel),
                            onClick = { onSelectQuality(QualityTier.HIGH) },
                            modifier = Modifier
                                .weight(0.85f)
                                .testTag("btn_quality_high")
                        )
                        GlassPillButton(
                            label = autoLabel,
                            selected = state.autoQualityEnabled,
                            enabled = true,
                            contentDesc = stringResource(R.string.hud_cd_auto_quality),
                            onClick = onToggleAutoQuality,
                            modifier = Modifier
                                .weight(0.9f)
                                .testTag("btn_auto_quality")
                        )
                        GlassPillButton(
                            label = paletteLabel,
                            selected = true,
                            enabled = true,
                            contentDesc = stringResource(R.string.hud_cd_palette, paletteLabel),
                            onClick = onCyclePalette,
                            modifier = Modifier
                                .weight(1.05f)
                                .testTag("btn_palette_cycle")
                        )
                    }

                    // MP4 Resolution Preset + ASMR Volume
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val resLabel = if (state.resolutionPreset == VideoResolutionPreset.HD_720P) {
                            stringResource(R.string.hud_res_720p)
                        } else {
                            stringResource(R.string.hud_res_1080p)
                        }
                        GlassPillButton(
                            label = resLabel,
                            selected = state.resolutionPreset == VideoResolutionPreset.FHD_1080P,
                            enabled = !state.isRecording,
                            contentDesc = stringResource(R.string.hud_cd_res_preset, resLabel),
                            onClick = onCycleResolutionPreset,
                            modifier = Modifier
                                .widthIn(min = 76.dp)
                                .testTag("btn_rec_resolution")
                        )

                        if (state.audioEnabled) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "${stringResource(R.string.hud_label_volume)} ${(state.audioVolume * 100f).roundToInt()}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = InkSecondary
                                )
                                GlowingTrackSlider(
                                    value = state.audioVolume,
                                    onValueChange = onAudioVolumeChange,
                                    valueRange = 0f..1f,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(28.dp)
                                        .testTag("slider_asmr_volume")
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }

                    // Deep Telemetry Grid
                    val naText = stringResource(R.string.hud_value_na)
                    val gpuText = if (state.isGpuTimingSupported && state.gpuFrameMs >= 0f) {
                        String.format(Locale.US, "%.2f ms", state.gpuFrameMs)
                    } else {
                        naText
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        MetricCell(
                            label = stringResource(R.string.hud_label_cpu_submit),
                            value = String.format(Locale.US, "%.2f ms", state.cpuSubmitMs),
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = stringResource(R.string.hud_label_gpu_frame),
                            value = gpuText,
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = stringResource(R.string.hud_label_percentiles),
                            value = String.format(
                                Locale.US,
                                "%.1f / %.1f / %.1f",
                                state.p50FrameMs,
                                state.p95FrameMs,
                                state.p99FrameMs
                            ),
                            modifier = Modifier.weight(1.5f)
                        )
                        MetricCell(
                            label = stringResource(R.string.hud_label_samples),
                            value = state.sampleCount.toString(),
                            modifier = Modifier.weight(0.75f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        MetricCell(
                            label = stringResource(R.string.hud_label_physics_step),
                            value = String.format(Locale.US, "%.2f ms", state.physicsStepMs),
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = stringResource(R.string.hud_label_max_overlap),
                            value = String.format(Locale.US, "%.4f", state.maxOverlap),
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = stringResource(R.string.hud_label_boundary_pen),
                            value = String.format(Locale.US, "%.4f", state.boundaryPenetration),
                            modifier = Modifier.weight(1f)
                        )
                        MetricCell(
                            label = stringResource(R.string.hud_label_heap_mb),
                            value = String.format(Locale.US, "%.1f MB", state.heapMemoryMb),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("txt_heap_mb")
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun HiddenHudToggleButton(
    isRecording: Boolean,
    recordingDurationSec: Float,
    onShowHud: () -> Unit,
    modifier: Modifier = Modifier
) {
    val showDesc = stringResource(R.string.hud_show_ui)
    val cornerAlpha = if (isRecording) 0.65f else 0.28f

    Surface(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .graphicsLayer { alpha = cornerAlpha },
        shape = RoundedCornerShape(14.dp),
        color = Color(0xCC0D1326),
        border = BorderStroke(
            width = 1.dp,
            color = if (isRecording) RecordCrimson else CyanPulse.copy(alpha = 0.55f)
        )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(start = if (isRecording) 10.dp else 0.dp)
        ) {
            if (isRecording) {
                Text(
                    text = stringResource(R.string.hud_recording_timer, formatDurationMmSs(recordingDurationSec)),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = RecordCrimson
                )
            }
            IconButton(
                onClick = onShowHud,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("btn_toggle_hud")
                    .semantics { contentDescription = showDesc }
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_visibility),
                    contentDescription = showDesc,
                    tint = CyanPulse,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
fun RecordedVideoBanner(
    video: RecordedVideoResult?,
    errorMessage: String?,
    onShare: (RecordedVideoResult) -> Unit,
    onOpen: (RecordedVideoResult) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (video == null && errorMessage == null) return
    val isError = video == null && errorMessage != null

    val exportSuccessComposition by rememberLottieComposition(
        LottieCompositionSpec.RawRes(R.raw.lottie_export_success)
    )

    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("card_export_ready"),
        shape = RoundedCornerShape(18.dp),
        isAlert = isError
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (video != null) {
                    LottieAnimation(
                        composition = exportSuccessComposition,
                        iterations = 1,
                        isPlaying = true,
                        modifier = Modifier.size(42.dp)
                    )
                }
                Text(
                    text = if (video != null) {
                        stringResource(
                            R.string.hud_export_saved,
                            video.displayName,
                            video.resolutionLabel,
                            video.frameCount
                        )
                    } else {
                        errorMessage.orEmpty()
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isError) RecordCrimson else InkPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (video != null) {
                    GlassPillButton(
                        label = stringResource(R.string.hud_export_share),
                        selected = true,
                        enabled = true,
                        contentDesc = stringResource(R.string.hud_export_share),
                        onClick = { onShare(video) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("btn_share_mp4")
                    )
                    GlassPillButton(
                        label = stringResource(R.string.hud_export_open),
                        selected = false,
                        enabled = true,
                        contentDesc = stringResource(R.string.hud_export_open),
                        onClick = { onOpen(video) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("btn_open_mp4")
                    )
                }
                GlassPillButton(
                    label = stringResource(R.string.hud_export_dismiss),
                    selected = false,
                    enabled = true,
                    contentDesc = stringResource(R.string.hud_export_dismiss),
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_dismiss_mp4")
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(
    text: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = AmberSlowdown.copy(alpha = 0.2f),
        border = BorderStroke(1.dp, AmberSlowdown),
        modifier = modifier
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = AmberSlowdown
        )
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = Color(0x66162038),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                color = InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp
                ),
                color = InkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatDurationMmSs(seconds: Float): String {
    val totalSec = seconds.coerceAtLeast(0f).toInt()
    val mins = totalSec / 60
    val secs = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun formatCompactParticles(count: Int): String {
    return if (count >= 1000) {
        String.format(Locale.US, "%.1fk", count / 1000f)
    } else {
        count.toString()
    }
}
