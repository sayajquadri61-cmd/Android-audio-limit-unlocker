package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AmberPeak
import com.example.ui.theme.CoralClip
import com.example.ui.theme.CyanSignal
import com.example.ui.theme.SlateOutline
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun StatusPill(
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = accentColor.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accentColor),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = accentColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun GainArcGauge(
    gainDb: Float,
    maxGainDb: Float = 15f,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val animatedGain by animateFloatAsState(
        targetValue = if (isActive) gainDb else 0f,
        animationSpec = spring(stiffness = 380f),
        label = "gainArc",
    )
    val activeColor by animateColorAsState(
        targetValue = when {
            !isActive -> MaterialTheme.colorScheme.outline
            gainDb >= 11f -> CoralClip
            gainDb >= 7.5f -> AmberPeak
            else -> CyanSignal
        },
        label = "gainColor",
    )

    val perceivedBoostPct = ((gainDb / 6.0f) * 20f).roundToInt().coerceAtLeast(0)

    Box(
        modifier = modifier.size(188.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(180.dp)) {
            val strokePx = 14.dp.toPx()
            val arcSize = Size(size.width - strokePx * 2, size.height - strokePx * 2)
            val topLeft = Offset(strokePx, strokePx)
            val startAngle = 140f
            val totalSweep = 260f

            // Track background
            drawArc(
                color = SlateOutline.copy(alpha = 0.45f),
                startAngle = startAngle,
                sweepAngle = totalSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )

            // Active gradient arc
            val progress = (animatedGain / maxGainDb).coerceIn(0f, 1f)
            if (progress > 0.005f) {
                drawArc(
                    brush = Brush.sweepGradient(
                        0.0f to CyanSignal,
                        0.55f to AmberPeak,
                        0.9f to CoralClip,
                    ),
                    startAngle = startAngle,
                    sweepAngle = totalSweep * progress,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }

            // Precision hardware tick marks
            val center = Offset(size.width / 2f, size.height / 2f)
            val tickRadiusOuter = size.width / 2f - strokePx * 1.95f
            val tickRadiusInner = tickRadiusOuter - 7.dp.toPx()
            val steps = 15
            for (i in 0..steps) {
                val angleDeg = startAngle + (totalSweep * i / steps.toFloat())
                val rad = angleDeg * (PI / 180.0)
                val p1 = Offset(
                    center.x + (tickRadiusInner * cos(rad)).toFloat(),
                    center.y + (tickRadiusInner * sin(rad)).toFloat(),
                )
                val p2 = Offset(
                    center.x + (tickRadiusOuter * cos(rad)).toFloat(),
                    center.y + (tickRadiusOuter * sin(rad)).toFloat(),
                )
                val lit = (i.toFloat() / steps) <= progress && isActive
                drawLine(
                    color = if (lit) activeColor else SlateOutline.copy(alpha = 0.55f),
                    start = p1,
                    end = p2,
                    strokeWidth = if (i % 5 == 0) 2.2.dp.toPx() else 1.2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (isActive) "HAL GAIN" else "STANDBY",
                style = MaterialTheme.typography.labelSmall,
                color = if (isActive) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "+${String.format("%.1f", gainDb)} dB",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "+$perceivedBoostPct% headroom",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun StereoPeakMeter(
    leftLevel: Float,
    rightLevel: Float,
    labelLeft: String = "L",
    labelRight: String = "R",
    modifier: Modifier = Modifier,
) {
    val animL by animateFloatAsState(targetValue = leftLevel.coerceIn(0f, 1f), label = "vuL")
    val animR by animateFloatAsState(targetValue = rightLevel.coerceIn(0f, 1f), label = "vuR")

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SingleChannelMeter(label = labelLeft, level = animL)
        SingleChannelMeter(label = labelRight, level = animR)
    }
}

@Composable
private fun SingleChannelMeter(label: String, level: Float) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(16.dp),
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(10.dp),
        ) {
            val segments = 24
            val gap = 3.dp.toPx()
            val segWidth = (size.width - gap * (segments - 1)) / segments
            val litCount = (level * segments).roundToInt()

            for (i in 0 until segments) {
                val x = i * (segWidth + gap)
                val segColor = when {
                    i >= 20 -> CoralClip
                    i >= 15 -> AmberPeak
                    else -> CyanSignal
                }
                val active = i < litCount
                drawRoundRect(
                    color = if (active) segColor else SlateOutline.copy(alpha = 0.35f),
                    topLeft = Offset(x, 0f),
                    size = Size(segWidth, size.height),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
            }
        }
    }
}

@Composable
fun FrequencyCurveCanvas(
    bandGainsDb: List<Float>,
    modifier: Modifier = Modifier,
) {
    val surfaceColor = MaterialTheme.colorScheme.surface
    val surfaceBorder = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(136.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(surfaceColor)
            .border(1.dp, surfaceBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 14.dp),
    ) {
        val midY = size.height / 2f
        val count = bandGainsDb.size.coerceAtLeast(2)

        // Horizontal dB grid lines (+12, +6, 0, -6, -12)
        for (step in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val y = size.height * step
            drawLine(
                color = if (step == 0.5f) SlateOutline else SlateOutline.copy(alpha = 0.35f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = if (step == 0.5f) 1.5.dp.toPx() else 0.8.dp.toPx(),
            )
        }

        val points = bandGainsDb.mapIndexed { idx, gain ->
            val x = (idx.toFloat() / (count - 1)) * size.width
            val norm = (gain / 12f).coerceIn(-1f, 1f)
            val y = midY - norm * (size.height * 0.44f)
            Offset(x, y)
        }

        val linePath = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 0 until points.size - 1) {
                val p0 = points[i]
                val p1 = points[i + 1]
                val cx = (p0.x + p1.x) / 2f
                cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
            }
        }

        val fillPath = Path().apply {
            addPath(linePath)
            lineTo(points.last().x, midY)
            lineTo(points.first().x, midY)
            close()
        }

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    CyanSignal.copy(alpha = 0.28f),
                    CyanSignal.copy(alpha = 0.04f),
                    AmberPeak.copy(alpha = 0.14f),
                ),
            ),
        )

        drawPath(
            path = linePath,
            color = CyanSignal,
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
        )

        points.forEach { pt ->
            drawCircle(
                color = surfaceColor,
                radius = 4.5.dp.toPx(),
                center = pt,
            )
            drawCircle(
                color = AmberPeak,
                radius = 3.dp.toPx(),
                center = pt,
            )
        }
    }
}

@Composable
fun TelemetryTile(
    title: String,
    value: String,
    subtitle: String? = null,
    accent: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = accent,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}
