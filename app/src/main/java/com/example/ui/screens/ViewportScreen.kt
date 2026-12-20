package com.example.ui.screens

import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Grid4x4
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Texture
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.engine.BspScene
import com.example.engine.EngineTelemetry
import com.example.engine.Gles3ViewportRenderer
import com.example.engine.RenderMode
import com.example.engine.Ue1DecodedTexture
import com.example.engine.VfsEntry
import com.example.ui.components.SpectatorVerticalPad
import com.example.ui.components.StatusBadge
import com.example.ui.components.VirtualJoystick
import java.util.Locale

@Composable
fun ViewportScreen(
    telemetry: EngineTelemetry,
    showGrid: Boolean,
    isPaused: Boolean,
    bspScene: BspScene?,
    bspTextures: List<Ue1DecodedTexture>,
    renderMode: RenderMode,
    availableMaps: List<VfsEntry>,
    onTelemetryUpdate: (EngineTelemetry) -> Unit,
    onToggleGrid: () -> Unit,
    onTogglePaused: () -> Unit,
    onCycleRenderMode: () -> Unit,
    onSelectMap: (VfsEntry) -> Unit,
    onClearBsp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showMapMenu by remember { mutableStateOf(false) }
    var speedBoost by remember { mutableStateOf(false) }

    val renderer = remember {
        Gles3ViewportRenderer(onTelemetryUpdate = onTelemetryUpdate)
    }

    LaunchedEffect(showGrid) { renderer.setShowGrid(showGrid) }
    LaunchedEffect(isPaused) { renderer.setPaused(isPaused) }
    LaunchedEffect(renderMode) { renderer.setRenderMode(renderMode) }
    LaunchedEffect(speedBoost) { renderer.setSpeedMultiplier(if (speedBoost) 2.5f else 1f) }
    LaunchedEffect(bspScene, bspTextures) {
        if (bspScene != null) {
            renderer.setBspScene(bspScene, bspTextures)
        } else {
            renderer.clearBspScene()
        }
    }

    val glSurfaceView = remember {
        GLSurfaceView(context).apply {
            setEGLContextClientVersion(3)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            this.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
    }

    DisposableEffect(lifecycleOwner, glSurfaceView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glSurfaceView.onResume()
                Lifecycle.Event.ON_PAUSE -> glSurfaceView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = { glSurfaceView },
            modifier = Modifier
                .fillMaxSize()
                .testTag("gles3_surface_view")
        )

        // Subtle tactical center reticle
        val reticleColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        Canvas(
            modifier = Modifier
                .size(36.dp)
                .align(Alignment.Center)
        ) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val gap = 6f
            val arm = 14f
            drawLine(reticleColor, Offset(c.x - arm, c.y), Offset(c.x - gap, c.y), strokeWidth = 2f)
            drawLine(reticleColor, Offset(c.x + gap, c.y), Offset(c.x + arm, c.y), strokeWidth = 2f)
            drawLine(reticleColor, Offset(c.x, c.y - arm), Offset(c.x, c.y - gap), strokeWidth = 2f)
            drawLine(reticleColor, Offset(c.x, c.y + gap), Offset(c.x, c.y + arm), strokeWidth = 2f)
            drawCircle(reticleColor, radius = 2f, center = c)
        }

        // Top floating telemetry bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.80f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = bspScene?.mapLabel?.ifBlank { null }
                            ?: stringResource(R.string.viewport_hud_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    if (bspScene != null) {
                        Text(
                            text = "${bspScene.formatLabel} · ${bspScene.nodeCount} NODES · ${bspScene.polygonCount} POLYS · ${bspScene.vertexCount} VERTS · ${bspScene.triangleCount} TRIS",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.viewport_no_map_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = String.format(
                            Locale.US,
                            "POS %.1f, %.1f, %.1f  |  YAW %.0f°  PIT %.0f°",
                            telemetry.posX,
                            telemetry.posY,
                            telemetry.posZ,
                            telemetry.yawDeg,
                            telemetry.pitchDeg
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    StatusBadge(
                        text = if (telemetry.usingNdk) {
                            stringResource(R.string.viewport_backend_ndk)
                        } else {
                            stringResource(R.string.viewport_backend_jvm)
                        },
                        accentColor = if (telemetry.usingNdk) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.secondary
                        },
                        containerColor = if (telemetry.usingNdk) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = String.format(Locale.US, "%.0f FPS", telemetry.fps),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Compact camera & render-mode action bar
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val btnColors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.80f),
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
                FilledTonalIconButton(
                    onClick = onToggleGrid,
                    colors = btnColors,
                    modifier = Modifier.testTag("toggle_grid_button")
                ) {
                    Icon(
                        imageVector = if (showGrid) Icons.Filled.GridOn else Icons.Filled.GridOff,
                        contentDescription = stringResource(R.string.viewport_toggle_grid)
                    )
                }
                FilledTonalIconButton(
                    onClick = onTogglePaused,
                    colors = btnColors,
                    modifier = Modifier.testTag("toggle_pause_button")
                ) {
                    Icon(
                        imageVector = if (isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        contentDescription = stringResource(R.string.viewport_toggle_pause)
                    )
                }
                FilledTonalIconButton(
                    onClick = { renderer.resetCamera() },
                    colors = btnColors,
                    modifier = Modifier.testTag("reset_camera_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.RestartAlt,
                        contentDescription = stringResource(R.string.viewport_reset_camera)
                    )
                }
                FilledTonalIconButton(
                    onClick = onCycleRenderMode,
                    colors = btnColors,
                    modifier = Modifier.testTag("cycle_render_mode_button")
                ) {
                    Icon(
                        imageVector = when (renderMode) {
                            RenderMode.TEXTURED -> Icons.Filled.Texture
                            RenderMode.SOLID_LIT -> Icons.Filled.Layers
                            RenderMode.WIREFRAME -> Icons.Filled.Grid4x4
                        },
                        contentDescription = stringResource(R.string.viewport_cycle_mode)
                    )
                }
                FilledTonalIconButton(
                    onClick = { speedBoost = !speedBoost },
                    colors = if (speedBoost) {
                        IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                    } else btnColors,
                    modifier = Modifier.testTag("toggle_speed_boost_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Speed,
                        contentDescription = stringResource(R.string.viewport_speed_boost)
                    )
                }
                if (availableMaps.isNotEmpty()) {
                    Box {
                        FilledTonalIconButton(
                            onClick = { showMapMenu = true },
                            colors = btnColors,
                            modifier = Modifier.testTag("viewport_map_picker_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Map,
                                contentDescription = stringResource(R.string.viewport_pick_map)
                            )
                        }
                        DropdownMenu(
                            expanded = showMapMenu,
                            onDismissRequest = { showMapMenu = false }
                        ) {
                            availableMaps.forEach { entry ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = entry.fileName,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    onClick = {
                                        showMapMenu = false
                                        onSelectMap(entry)
                                    }
                                )
                            }
                        }
                    }
                }
                if (bspScene != null) {
                    FilledTonalIconButton(
                        onClick = onClearBsp,
                        colors = btnColors,
                        modifier = Modifier.testTag("clear_bsp_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.viewport_clear_bsp)
                        )
                    }
                }
                StatusBadge(
                    text = if (speedBoost) "2.5× ${renderMode.label.uppercase(Locale.US)}" else renderMode.label.uppercase(Locale.US),
                    accentColor = MaterialTheme.colorScheme.primary,
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.80f)
                )
            }
        }

        // Bottom spectator twin-stick + Z-axis elevation touch controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                VirtualJoystick(
                    label = "MOVE",
                    accentColor = MaterialTheme.colorScheme.primary,
                    contentDesc = stringResource(R.string.viewport_move_stick_desc),
                    modifier = Modifier.testTag("move_joystick"),
                    onVectorChange = { x, y -> renderer.setMoveInput(x, y) }
                )
                SpectatorVerticalPad(
                    upContentDesc = stringResource(R.string.viewport_move_up_desc),
                    downContentDesc = stringResource(R.string.viewport_move_down_desc),
                    accentColor = MaterialTheme.colorScheme.tertiary,
                    onVerticalChange = { z -> renderer.setVerticalInput(z) },
                    modifier = Modifier.testTag("vertical_elevation_pad")
                )
            }
            VirtualJoystick(
                label = "LOOK",
                accentColor = MaterialTheme.colorScheme.secondary,
                contentDesc = stringResource(R.string.viewport_look_stick_desc),
                modifier = Modifier.testTag("look_joystick"),
                onVectorChange = { yaw, pitch -> renderer.setLookInput(yaw, pitch) }
            )
        }
    }
}
