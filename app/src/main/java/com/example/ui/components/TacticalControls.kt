package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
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
    val currentCallback by rememberUpdatedState(onVectorChange)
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

                    fun updateFromPosition(pos: Offset) {
                        val dx = pos.x - radius
                        val dy = pos.y - radius
                        val dist = hypot(dx, dy)
                        if (dist < 1e-3f) {
                            knobOffset = Offset.Zero
                            currentCallback(0f, 0f)
                            return
                        }
                        val clamped = minOf(dist, maxTravel)
                        val nx = (dx / dist) * (clamped / maxTravel)
                        val ny = (dy / dist) * (clamped / maxTravel)
                        knobOffset = Offset((dx / dist) * clamped, (dy / dist) * clamped)
                        currentCallback(nx, -ny)
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val pointerId = down.id
                        down.consume()
                        updateFromPosition(down.position)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                updateFromPosition(change.position)
                            }
                        } finally {
                            knobOffset = Offset.Zero
                            currentCallback(0f, 0f)
                        }
                    }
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
fun SpectatorVerticalPad(
    upContentDesc: String,
    downContentDesc: String,
    accentColor: Color,
    onVerticalChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentCallback by rememberUpdatedState(onVerticalChange)
    var upHeld by remember { mutableStateOf(false) }
    var downHeld by remember { mutableStateOf(false) }

    fun emit() {
        val v = (if (upHeld) 1f else 0f) + (if (downHeld) -1f else 0f)
        currentCallback(v)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
    ) {
        VerticalHoldButton(
            icon = Icons.Filled.KeyboardArrowUp,
            label = "UP",
            contentDesc = upContentDesc,
            accentColor = accentColor,
            held = upHeld,
            testTag = "move_up_button",
            onHeldChange = {
                upHeld = it
                emit()
            }
        )
        VerticalHoldButton(
            icon = Icons.Filled.KeyboardArrowDown,
            label = "DN",
            contentDesc = downContentDesc,
            accentColor = accentColor,
            held = downHeld,
            testTag = "move_down_button",
            onHeldChange = {
                downHeld = it
                emit()
            }
        )
        Text(
            text = "Z-AXIS",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun VerticalHoldButton(
    icon: ImageVector,
    label: String,
    contentDesc: String,
    accentColor: Color,
    held: Boolean,
    testTag: String,
    onHeldChange: (Boolean) -> Unit
) {
    val currentHeldChange by rememberUpdatedState(onHeldChange)
    val bg = if (held) {
        accentColor.copy(alpha = 0.28f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.68f)
    }
    val stroke = if (held) {
        accentColor
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.85f)
    }
    val content = if (held) accentColor else MaterialTheme.colorScheme.onSurface

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, stroke, RoundedCornerShape(12.dp))
            .semantics { contentDescription = contentDesc }
            .testTag(testTag)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    down.consume()
                    currentHeldChange(true)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                        }
                    } finally {
                        currentHeldChange(false)
                    }
                }
            }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = content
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

@Composable
fun TacticalActionButton(
    label: String,
    contentDesc: String,
    accentColor: Color,
    testTag: String,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    onPressedChange: (Boolean) -> Unit,
    onTapPulse: () -> Unit = {}
) {
    var held by remember { mutableStateOf(false) }
    val currentHeldChange by rememberUpdatedState(onPressedChange)
    val currentPulse by rememberUpdatedState(onTapPulse)

    val bg = if (held) {
        accentColor.copy(alpha = 0.34f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
    }
    val stroke = if (held) {
        accentColor
    } else {
        accentColor.copy(alpha = 0.60f)
    }
    val content = if (held) accentColor else MaterialTheme.colorScheme.onSurface

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.5.dp, stroke, RoundedCornerShape(14.dp))
            .semantics { contentDescription = contentDesc }
            .testTag(testTag)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    down.consume()
                    held = true
                    currentPulse()
                    currentHeldChange(true)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                        }
                    } finally {
                        held = false
                        currentHeldChange(false)
                    }
                }
            }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = content
        )
    }
}

