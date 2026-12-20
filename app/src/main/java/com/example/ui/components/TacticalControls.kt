package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.hypot

@Composable
fun VirtualJoystick(
    label: String,
    accentColor: Color,
    contentDesc: String,
    modifier: Modifier = Modifier,
    size: Dp = 116.dp,
    onVectorChange: (x: Float, y: Float) -> Unit
) {
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    val primary = accentColor
    val surface = MaterialTheme.colorScheme.surface.copy(alpha = 0.62f)
    val border = MaterialTheme.colorScheme.outline.copy(alpha = 0.85f)

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Box(
            modifier = Modifier
                .size(size)
                .semantics { contentDescription = contentDesc }
                .pointerInput(Unit) {
                    val radius = this.size.width / 2f
                    val maxTravel = radius * 0.62f
                    detectDragGestures(
                        onDragStart = { offset ->
                            val dx = offset.x - radius
                            val dy = offset.y - radius
                            val dist = hypot(dx, dy).coerceAtLeast(1e-3f)
                            val clamped = minOf(dist, maxTravel)
                            val nx = (dx / dist) * (clamped / maxTravel)
                            val ny = (dy / dist) * (clamped / maxTravel)
                            knobOffset = Offset((dx / dist) * clamped, (dy / dist) * clamped)
                            onVectorChange(nx, -ny)
                        },
                        onDragEnd = {
                            knobOffset = Offset.Zero
                            onVectorChange(0f, 0f)
                        },
                        onDragCancel = {
                            knobOffset = Offset.Zero
                            onVectorChange(0f, 0f)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val dx = change.position.x - radius
                            val dy = change.position.y - radius
                            val dist = hypot(dx, dy).coerceAtLeast(1e-3f)
                            val clamped = minOf(dist, maxTravel)
                            val nx = (dx / dist) * (clamped / maxTravel)
                            val ny = (dy / dist) * (clamped / maxTravel)
                            knobOffset = Offset((dx / dist) * clamped, (dy / dist) * clamped)
                            onVectorChange(nx, -ny)
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val outerR = this.size.minDimension / 2f - 4f

                drawCircle(color = surface, radius = outerR, center = center)
                drawCircle(color = border, radius = outerR, center = center, style = Stroke(width = 2.5f))
                drawCircle(
                    color = primary.copy(alpha = 0.28f),
                    radius = outerR * 0.45f,
                    center = center,
                    style = Stroke(width = 1.5f)
                )

                // Cardinal ticks
                drawLine(border, Offset(center.x, 10f), Offset(center.x, 22f), strokeWidth = 2f)
                drawLine(border, Offset(center.x, this.size.height - 22f), Offset(center.x, this.size.height - 10f), strokeWidth = 2f)
                drawLine(border, Offset(10f, center.y), Offset(22f, center.y), strokeWidth = 2f)
                drawLine(border, Offset(this.size.width - 22f, center.y), Offset(this.size.width - 10f, center.y), strokeWidth = 2f)

                val thumbCenter = center + knobOffset
                drawCircle(color = primary.copy(alpha = 0.25f), radius = outerR * 0.34f, center = thumbCenter)
                drawCircle(color = primary, radius = outerR * 0.26f, center = thumbCenter)
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

@Composable
fun StatusBadge(
    text: String,
    accentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(containerColor)
            .border(1.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Canvas(modifier = Modifier.size(6.dp)) {
            drawCircle(color = accentColor)
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = accentColor
        )
    }
}
