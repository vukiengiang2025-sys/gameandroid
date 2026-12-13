package com.example.benchmark

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import com.example.R
import com.example.features.sandbox.SandboxTool
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.GlassPillButton
import com.example.ui.theme.GlassSurface
import com.example.ui.theme.GlowingTrackSlider
import com.example.ui.theme.IndigoOrbit
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MagentaGlow
import com.example.ui.theme.TealAccent
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Fluid Glassmorphic Sandbox Bottom Dock with spring-bouncing tool buttons, haptic feedback,
 * glowing custom track sliders, and compact media-style Replay & Timeline transport controls.
 */
@Composable
fun SandboxBottomDock(
    state: BenchmarkHudSnapshot,
    onSelectTool: (SandboxTool) -> Unit,
    onUndoWall: () -> Unit,
    onClearWalls: () -> Unit,
    onClearFields: () -> Unit,
    onCyclePortalReplication: () -> Unit,
    onResetMode: () -> Unit,
    onGravityChange: (Float) -> Unit,
    onRestitutionChange: (Float) -> Unit,
    onToggleReplayPause: () -> Unit,
    onCycleReplaySpeed: () -> Unit,
    onScrubTimeline: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current

    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(22.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Spring-bounce Tool Brush Bar with Haptic Feedback
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val spawnLabel = stringResource(R.string.hud_tool_spawn)
                val wallLabel = stringResource(R.string.hud_tool_wall)
                val holeLabel = stringResource(R.string.hud_tool_black_hole)
                val repelLabel = stringResource(R.string.hud_tool_repulsor)
                val portalLabel = stringResource(R.string.hud_tool_portal)

                fun selectWithHaptic(tool: SandboxTool) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectTool(tool)
                }

                GlassPillButton(
                    label = spawnLabel,
                    selected = state.sandboxTool == SandboxTool.SPAWN,
                    enabled = true,
                    bounceOnSelect = true,
                    contentDesc = stringResource(R.string.hud_cd_sandbox_tool, spawnLabel),
                    onClick = { selectWithHaptic(SandboxTool.SPAWN) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_tool_spawn")
                )
                GlassPillButton(
                    label = wallLabel,
                    selected = state.sandboxTool == SandboxTool.WALL,
                    enabled = true,
                    bounceOnSelect = true,
                    contentDesc = stringResource(R.string.hud_cd_sandbox_tool, wallLabel),
                    onClick = { selectWithHaptic(SandboxTool.WALL) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_tool_wall")
                )
                GlassPillButton(
                    label = holeLabel,
                    selected = state.sandboxTool == SandboxTool.BLACK_HOLE,
                    enabled = true,
                    bounceOnSelect = true,
                    contentDesc = stringResource(R.string.hud_cd_sandbox_tool, holeLabel),
                    onClick = { selectWithHaptic(SandboxTool.BLACK_HOLE) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_tool_black_hole")
                )
                GlassPillButton(
                    label = repelLabel,
                    selected = state.sandboxTool == SandboxTool.REPULSOR,
                    enabled = true,
                    bounceOnSelect = true,
                    contentDesc = stringResource(R.string.hud_cd_sandbox_tool, repelLabel),
                    onClick = { selectWithHaptic(SandboxTool.REPULSOR) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_tool_repulsor")
                )
                GlassPillButton(
                    label = portalLabel,
                    selected = state.sandboxTool == SandboxTool.PORTAL_A_B,
                    enabled = true,
                    bounceOnSelect = true,
                    contentDesc = stringResource(R.string.hud_cd_sandbox_tool, portalLabel),
                    onClick = { selectWithHaptic(SandboxTool.PORTAL_A_B) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_tool_portal")
                )
            }

            // Quick Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassPillButton(
                    label = stringResource(R.string.hud_undo_wall),
                    selected = false,
                    enabled = true,
                    contentDesc = stringResource(R.string.hud_undo_wall),
                    onClick = onUndoWall,
                    modifier = Modifier
                        .weight(0.85f)
                        .testTag("btn_undo_wall")
                )
                GlassPillButton(
                    label = stringResource(R.string.hud_clear_walls),
                    selected = false,
                    enabled = true,
                    contentDesc = stringResource(R.string.hud_clear_walls),
                    onClick = onClearWalls,
                    modifier = Modifier
                        .weight(1.05f)
                        .testTag("btn_clear_walls")
                )
                GlassPillButton(
                    label = stringResource(R.string.hud_clear_fields),
                    selected = false,
                    enabled = true,
                    contentDesc = stringResource(R.string.hud_clear_fields),
                    onClick = onClearFields,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_clear_fields")
                )
                GlassPillButton(
                    label = stringResource(R.string.hud_label_portal_mult, state.portalReplication),
                    selected = state.portalReplication > 1,
                    enabled = true,
                    contentDesc = stringResource(R.string.hud_label_portal_mult, state.portalReplication),
                    onClick = onCyclePortalReplication,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("btn_portal_mult")
                )
                GlassPillButton(
                    label = stringResource(R.string.hud_reset_mode),
                    selected = false,
                    enabled = true,
                    contentDesc = stringResource(R.string.hud_cd_reset_mode),
                    onClick = onResetMode,
                    modifier = Modifier
                        .weight(1.1f)
                        .testTag("btn_reset_mode")
                )
            }

            // Glowing Physics Parameter Sliders (Gravity & Bounce)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.hud_label_gravity, state.sandboxGravityY),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = InkSecondary,
                        maxLines = 1
                    )
                    GlowingTrackSlider(
                        value = state.sandboxGravityY,
                        onValueChange = onGravityChange,
                        valueRange = -40f..20f,
                        accentStart = CyanPulse,
                        accentEnd = IndigoOrbit,
                        modifier = Modifier
                            .height(28.dp)
                            .testTag("slider_gravity")
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.hud_label_bounce, state.sandboxRestitution),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = InkSecondary,
                        maxLines = 1
                    )
                    GlowingTrackSlider(
                        value = state.sandboxRestitution,
                        onValueChange = onRestitutionChange,
                        valueRange = 0.10f..0.98f,
                        accentStart = IndigoOrbit,
                        accentEnd = MagentaGlow,
                        modifier = Modifier
                            .height(28.dp)
                            .testTag("slider_bounce")
                    )
                }
            }

            // Compact Media-Player Replay & Timeline Transport Strip
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0x66162038),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.09f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassPillButton(
                        label = if (state.isReplayPaused) {
                            stringResource(R.string.hud_replay_play)
                        } else {
                            stringResource(R.string.hud_replay_pause)
                        },
                        selected = state.isReplayPaused,
                        enabled = true,
                        contentDesc = stringResource(R.string.hud_cd_replay_play_pause),
                        onClick = onToggleReplayPause,
                        modifier = Modifier
                            .weight(0.95f)
                            .testTag("btn_replay_play_pause")
                    )

                    val maxIdx = (state.replayCount - 1).coerceAtLeast(1)
                    Column(modifier = Modifier.weight(2.1f)) {
                        Text(
                            text = stringResource(
                                R.string.hud_label_timeline,
                                state.replayIndex + 1,
                                state.replayCount.coerceAtLeast(1),
                                state.replayTimeSec
                            ),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp
                            ),
                            color = InkSecondary,
                            maxLines = 1
                        )
                        GlowingTrackSlider(
                            value = state.replayIndex.toFloat().coerceIn(0f, maxIdx.toFloat()),
                            onValueChange = { raw ->
                                onScrubTimeline(raw.roundToInt().coerceIn(0, (state.replayCount - 1).coerceAtLeast(0)))
                            },
                            enabled = state.replayCount > 1,
                            valueRange = 0f..maxIdx.toFloat(),
                            steps = (state.replayCount - 2).coerceAtLeast(0),
                            accentStart = TealAccent,
                            accentEnd = CyanPulse,
                            modifier = Modifier
                                .height(26.dp)
                                .testTag("slider_replay_timeline")
                        )
                    }

                    GlassPillButton(
                        label = String.format(Locale.US, "%.1fx", state.replaySpeed),
                        selected = state.replaySpeed != 1.0f,
                        enabled = true,
                        contentDesc = stringResource(R.string.hud_cd_replay_speed),
                        onClick = onCycleReplaySpeed,
                        modifier = Modifier
                            .weight(0.85f)
                            .testTag("btn_replay_speed")
                    )
                }
            }
        }
    }
}

/**
 * Non-blocking Lottie touch/swipe hint displayed for the first 3 seconds upon entering Sandbox.
 */
@Composable
fun SandboxTouchHintOverlay(
    modifier: Modifier = Modifier
) {
    val touchHintComposition by rememberLottieComposition(
        LottieCompositionSpec.RawRes(R.raw.lottie_touch_hint)
    )

    GlassSurface(
        modifier = modifier
            .widthIn(max = 260.dp)
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(18.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            LottieAnimation(
                composition = touchHintComposition,
                iterations = LottieConstants.IterateForever,
                isPlaying = true,
                modifier = Modifier.size(46.dp)
            )
            Text(
                text = stringResource(R.string.hud_sandbox_hint),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = InkPrimary
            )
        }
    }
}
