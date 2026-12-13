package com.example.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Translucent cosmic glass panel inspired by Jetsnack/Crane layered surfaces.
 * Uses a 1.dp Cyan-to-Magenta gradient border and soft top highlight to float cleanly
 * above the glowing 60 FPS GLES particle canvas.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    isAlert: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val borderBrush = remember(isAlert) {
        if (isAlert) {
            Brush.linearGradient(
                colors = listOf(
                    RecordCrimson.copy(alpha = 0.85f),
                    MagentaGlow.copy(alpha = 0.55f),
                    RecordCrimson.copy(alpha = 0.70f)
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    CyanPulse.copy(alpha = 0.62f),
                    IndigoOrbit.copy(alpha = 0.28f),
                    MagentaGlow.copy(alpha = 0.52f)
                )
            )
        }
    }

    val topSheenBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.07f),
                Color.Transparent
            )
        )
    }

    Surface(
        modifier = modifier,
        shape = shape,
        color = GlassCosmicSurface,
        tonalElevation = 8.dp,
        border = BorderStroke(1.dp, borderBrush)
    ) {
        Box(
            modifier = Modifier
                .background(topSheenBrush)
                .fillMaxWidth()
        ) {
            content()
        }
    }
}

/**
 * Spring-animated sliding glowing capsule tab row for switching ParticleLab modes.
 */
@Composable
fun SlidingPillTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onTabSelected: (Int) -> Unit,
    testTags: List<String>,
    contentDescriptions: List<String>,
    modifier: Modifier = Modifier
) {
    val safeSelected = selectedIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
    val containerShape = RoundedCornerShape(14.dp)
    val pillShape = RoundedCornerShape(11.dp)
    val scrollState = androidx.compose.foundation.rememberScrollState()

    val pillFillBrush = remember {
        Brush.horizontalGradient(
            colors = listOf(
                CyanPulse.copy(alpha = 0.28f),
                IndigoOrbit.copy(alpha = 0.24f),
                MagentaGlow.copy(alpha = 0.28f)
            )
        )
    }
    val pillBorderBrush = remember {
        Brush.horizontalGradient(
            colors = listOf(
                CyanPulse.copy(alpha = 0.85f),
                MagentaGlow.copy(alpha = 0.78f)
            )
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(containerShape)
            .background(Color(0x66162038))
            .border(1.dp, Color.White.copy(alpha = 0.10f), containerShape)
            .padding(3.dp)
    ) {
        val tabCount = tabs.size.coerceAtLeast(1)
        val minTabWidth = 64.dp
        val fitWidth = maxWidth / tabCount
        val tabWidth = if (fitWidth >= minTabWidth) fitWidth else minTabWidth
        val totalContentWidth = tabWidth * tabCount
        val isScrollable = totalContentWidth > maxWidth

        androidx.compose.runtime.LaunchedEffect(safeSelected, isScrollable) {
            if (isScrollable) {
                val targetScrollRatio = safeSelected.toFloat() / (tabCount - 1).coerceAtLeast(1).toFloat()
                val targetPx = (scrollState.maxValue * targetScrollRatio).toInt()
                scrollState.animateScrollTo(targetPx)
            }
        }

        val indicatorOffset by animateDpAsState(
            targetValue = tabWidth * safeSelected,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow
            ),
            label = "sliding_pill_offset"
        )

        val scrollMod = if (isScrollable) {
            androidx.compose.foundation.horizontalScroll(
                Modifier.fillMaxSize(),
                state = scrollState
            )
        } else {
            Modifier.fillMaxSize()
        }

        Box(modifier = scrollMod) {
            Box(
                modifier = Modifier
                    .width(totalContentWidth)
                    .fillMaxHeight()
            ) {
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .clip(pillShape)
                        .background(pillFillBrush)
                        .border(1.dp, pillBorderBrush, pillShape)
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tabs.forEachIndexed { index, label ->
                        val isSelected = index == safeSelected
                        val textColor by animateColorAsState(
                            targetValue = if (isSelected) InkPrimary else InkSecondary,
                            animationSpec = tween(durationMillis = 180),
                            label = "tab_text_color_$index"
                        )
                        val interactionSource = remember(index) { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .width(tabWidth)
                                .fillMaxHeight()
                                .clip(pillShape)
                                .testTag(testTags.getOrElse(index) { "tab_$index" })
                                .semantics {
                                    contentDescription = contentDescriptions.getOrElse(index) { label }
                                }
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = ripple(color = CyanPulse),
                                    role = Role.Tab,
                                    onClick = { onTabSelected(index) }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 11.5.sp
                                ),
                                color = textColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact translucent telemetry chip for top header metrics (FPS, Active Particles, Uptime).
 */
@Composable
fun GlassMetricBadge(
    label: String,
    value: String,
    accent: Color = CyanPulse,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = Color(0x66162038),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                color = InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                ),
                color = InkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Glassmorphic interactive pill button with optional spring bounce scale on selection
 * and breathing glow animation (used by active REC MP4).
 */
@Composable
fun GlassPillButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    contentDesc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isAlert: Boolean = false,
    bounceOnSelect: Boolean = false,
    pulseGlow: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null
) {
    val activeAccent = if (isAlert) RecordCrimson else CyanPulse
    val targetScale = if (selected && bounceOnSelect) 1.06f else 1.0f
    val animScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "pill_bounce_scale"
    )

    val pulseAlpha = if (pulseGlow) {
        val transition = rememberInfiniteTransition(label = "rec_pulse_transition")
        val anim by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 720, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "rec_pulse_alpha"
        )
        anim
    } else {
        1.0f
    }

    val borderBrush = when {
        !enabled -> Brush.horizontalGradient(
            listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.14f))
        )
        isAlert -> Brush.horizontalGradient(
            listOf(
                RecordCrimson.copy(alpha = pulseAlpha),
                MagentaGlow.copy(alpha = pulseAlpha * 0.85f)
            )
        )
        selected -> Brush.horizontalGradient(
            listOf(
                CyanPulse.copy(alpha = 0.90f),
                MagentaGlow.copy(alpha = 0.72f)
            )
        )
        else -> Brush.horizontalGradient(
            listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.12f))
        )
    }

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .height(48.dp)
            .graphicsLayer {
                scaleX = animScale
                scaleY = animScale
            }
            .semantics { contentDescription = contentDesc },
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
        border = BorderStroke(if (selected && pulseGlow) 1.5.dp else 1.dp, borderBrush),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) {
                activeAccent.copy(alpha = if (pulseGlow) 0.16f + 0.14f * pulseAlpha else 0.20f)
            } else {
                Color(0x66162038)
            },
            contentColor = if (selected) {
                if (isAlert) RecordCrimson else InkPrimary
            } else {
                InkPrimary.copy(alpha = 0.90f)
            },
            disabledContainerColor = Color(0x33162038),
            disabledContentColor = InkSecondary.copy(alpha = 0.45f)
        )
    ) {
        if (leadingContent != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                leadingContent()
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 11.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 11.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Custom neon glowing track slider for Sandbox physics parameters and timeline scrubbing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlowingTrackSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    steps: Int = 0,
    accentStart: Color = CyanPulse,
    accentEnd: Color = MagentaGlow
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        steps = steps,
        enabled = enabled,
        modifier = modifier,
        thumb = {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White,
                                accentStart.copy(alpha = if (enabled) 0.9f else 0.4f),
                                accentEnd.copy(alpha = if (enabled) 0.35f else 0.1f)
                            )
                        ),
                        shape = CircleShape
                    )
                    .border(
                        width = 1.5.dp,
                        color = if (enabled) Color.White.copy(alpha = 0.9f) else InkSecondary.copy(alpha = 0.4f),
                        shape = CircleShape
                    )
            )
        },
        track = { sliderState ->
            val span = (sliderState.valueRange.endInclusive - sliderState.valueRange.start).coerceAtLeast(1e-5f)
            val fraction = ((sliderState.value - sliderState.valueRange.start) / span).coerceIn(0f, 1f)
            val activeBrush = remember(accentStart, accentEnd) {
                Brush.horizontalGradient(listOf(accentStart, accentEnd))
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
            ) {
                val trackHeight = 4.dp.toPx()
                val topY = (size.height - trackHeight) * 0.5f
                val corner = CornerRadius(trackHeight * 0.5f, trackHeight * 0.5f)

                drawRoundRect(
                    color = Color.White.copy(alpha = 0.14f),
                    topLeft = Offset(0f, topY),
                    size = Size(size.width, trackHeight),
                    cornerRadius = corner
                )

                val activeWidth = size.width * fraction
                if (activeWidth > 0f && enabled) {
                    drawRoundRect(
                        color = accentStart.copy(alpha = 0.25f),
                        topLeft = Offset(0f, topY - 2.dp.toPx()),
                        size = Size(activeWidth, trackHeight + 4.dp.toPx()),
                        cornerRadius = CornerRadius(trackHeight, trackHeight)
                    )
                    drawRoundRect(
                        brush = activeBrush,
                        topLeft = Offset(0f, topY),
                        size = Size(activeWidth, trackHeight),
                        cornerRadius = corner
                    )
                }
            }
        }
    )
}
