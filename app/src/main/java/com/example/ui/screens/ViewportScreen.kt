package com.example.ui.screens

import android.opengl.GLSurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Grid4x4
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Texture
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.example.engine.ControlMode
import com.example.engine.EngineTelemetry
import com.example.engine.Gles3ViewportRenderer
import com.example.engine.RenderMode
import com.example.engine.SimHudSnapshot
import com.example.engine.Ue1BootDiagnostics
import com.example.engine.Ue1DecodedTexture
import com.example.engine.Ue1WorldSnapshot
import com.example.engine.VfsEntry
import com.example.ui.components.SpectatorVerticalPad
import com.example.ui.components.StatusBadge
import com.example.ui.components.TacticalActionButton
import com.example.ui.components.VirtualJoystick
import java.util.Locale

@Composable
fun ViewportScreen(
    telemetry: EngineTelemetry,
    showGrid: Boolean,
    isPaused: Boolean,
    bspScene: BspScene?,
    bspTextures: List<Ue1DecodedTexture>,
    activeWorld: Ue1WorldSnapshot?,
    bootDiagnostics: Ue1BootDiagnostics,
    controlMode: ControlMode,
    hudSnapshot: SimHudSnapshot,
    renderMode: RenderMode,
    availableMaps: List<VfsEntry>,
    onTelemetryUpdate: (EngineTelemetry) -> Unit,
    onHudUpdate: (SimHudSnapshot) -> Unit,
    onToggleControlMode: () -> Unit,
    onToggleGrid: () -> Unit,
    onTogglePaused: () -> Unit,
    onCycleRenderMode: () -> Unit,
    onSelectMap: (VfsEntry) -> Unit,
    onBootEntry: () -> Unit,
    onClearBsp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showMapMenu by remember { mutableStateOf(false) }
    var showMenuOverlay by remember { mutableStateOf(false) }
    var speedBoost by remember { mutableStateOf(false) }
    var fireHeld by remember { mutableStateOf(false) }
    var jumpHeld by remember { mutableStateOf(false) }
    var useHeld by remember { mutableStateOf(false) }

    val renderer = remember {
        Gles3ViewportRenderer(
            onTelemetryUpdate = onTelemetryUpdate,
            onHudUpdate = onHudUpdate
        )
    }

    LaunchedEffect(showGrid) { renderer.setShowGrid(showGrid) }
    LaunchedEffect(isPaused) { renderer.setPaused(isPaused) }
    LaunchedEffect(renderMode) { renderer.setRenderMode(renderMode) }
    LaunchedEffect(controlMode) { renderer.setControlMode(controlMode) }
    LaunchedEffect(speedBoost) { renderer.setSpeedMultiplier(if (speedBoost) 2.5f else 1f) }
    LaunchedEffect(fireHeld, jumpHeld, useHeld) {
        renderer.setActionInputs(fireHeld, jumpHeld, useHeld)
    }
    LaunchedEffect(bspScene, bspTextures, activeWorld) {
        if (bspScene != null) {
            renderer.setBspScene(bspScene, bspTextures, activeWorld)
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

        // Subtle damage hit-flash vignette in PLAY mode
        if (controlMode == ControlMode.PLAY && hudSnapshot.damageFlash > 0.02f) {
            val alpha = (hudSnapshot.damageFlash * 0.38f).coerceIn(0f, 0.42f)
            val errColor = MaterialTheme.colorScheme.error
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color.Transparent, errColor.copy(alpha = alpha))
                        )
                    )
            )
        }

        // Dynamic tactical center reticle (expands briefly on weapon recoil/muzzle flash)
        val reticleColor = if (controlMode == ControlMode.PLAY && hudSnapshot.muzzleFlash > 0.1f) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.58f)
        }
        val recoilSpread = if (controlMode == ControlMode.PLAY) hudSnapshot.recoilKick * 8f else 0f
        Canvas(
            modifier = Modifier
                .size(44.dp)
                .align(Alignment.Center)
        ) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val gap = 6f + recoilSpread
            val arm = 15f + recoilSpread
            drawLine(reticleColor, Offset(c.x - arm, c.y), Offset(c.x - gap, c.y), strokeWidth = 2.2f)
            drawLine(reticleColor, Offset(c.x + gap, c.y), Offset(c.x + arm, c.y), strokeWidth = 2.2f)
            drawLine(reticleColor, Offset(c.x, c.y - arm), Offset(c.x, c.y - gap), strokeWidth = 2.2f)
            drawLine(reticleColor, Offset(c.x, c.y + gap), Offset(c.x, c.y + arm), strokeWidth = 2.2f)
            drawCircle(reticleColor, radius = 2.2f, center = c)
        }

        // Top floating minimal telemetry + quick action bar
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
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeWorld?.levelInfo?.title?.ifBlank { null }
                            ?: bspScene?.mapLabel?.ifBlank { null }
                            ?: stringResource(R.string.viewport_hud_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    if (bspScene != null) {
                        Text(
                            text = "${controlMode.label} · ${bspScene.triangleCount} TRIS · ${bootDiagnostics.actorCount} ACTORS · ${bootDiagnostics.triggerCount} TRIG",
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

            // Compact camera / mode / menu action strip
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val btnColors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.80f),
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
                FilledTonalIconButton(
                    onClick = { showMenuOverlay = !showMenuOverlay },
                    colors = if (showMenuOverlay) {
                        IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                    } else btnColors,
                    modifier = Modifier.testTag("viewport_menu_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Menu,
                        contentDescription = stringResource(R.string.viewport_menu_open)
                    )
                }
                FilledTonalIconButton(
                    onClick = onToggleControlMode,
                    colors = if (controlMode == ControlMode.PLAY) {
                        IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                    } else btnColors,
                    modifier = Modifier.testTag("toggle_control_mode_button")
                ) {
                    Icon(
                        imageVector = if (controlMode == ControlMode.PLAY) {
                            Icons.Filled.SportsEsports
                        } else {
                            Icons.Filled.Visibility
                        },
                        contentDescription = stringResource(R.string.viewport_toggle_mode)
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
                StatusBadge(
                    text = if (controlMode == ControlMode.PLAY) {
                        stringResource(R.string.viewport_mode_play)
                    } else {
                        if (speedBoost) "2.5× ${stringResource(R.string.viewport_mode_spec)}" else stringResource(R.string.viewport_mode_spec)
                    },
                    accentColor = if (controlMode == ControlMode.PLAY) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    },
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.80f)
                )
            }

            // Minimal HP / ARM / AMMO / SCORE status pill in PLAY mode (zero overlap with bottom sticks)
            AnimatedVisibility(
                visible = controlMode == ControlMode.PLAY && !showMenuOverlay,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.80f))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "HP ${hudSnapshot.health}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (hudSnapshot.health <= 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    LinearProgressIndicator(
                        progress = { (hudSnapshot.health.toFloat() / hudSnapshot.maxHealth.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        color = if (hudSnapshot.health <= 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .width(56.dp)
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                    Text(
                        text = "ARM ${hudSnapshot.armor}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "AMMO ${hudSnapshot.ammo}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    if (hudSnapshot.totalEnemies > 0) {
                        Text(
                            text = "E ${hudSnapshot.aliveEnemies}/${hudSnapshot.totalEnemies}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "PTS ${hudSnapshot.score}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Ephemeral simulation event toast (trigger activation, spawn, pickup, kill)
            AnimatedVisibility(
                visible = hudSnapshot.activeMessage.isNotBlank() && !showMenuOverlay,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Text(
                    text = hudSnapshot.activeMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
                        .border(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        // Bottom twin-stick + mode-specific controls (Action cluster in PLAY, Z-AXIS pad in SPEC)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                VirtualJoystick(
                    label = "MOVE",
                    accentColor = MaterialTheme.colorScheme.primary,
                    contentDesc = stringResource(R.string.viewport_move_stick_desc),
                    size = if (controlMode == ControlMode.PLAY) 104.dp else 112.dp,
                    modifier = Modifier.testTag("move_joystick"),
                    onVectorChange = { x, y -> renderer.setMoveInput(x, y) }
                )
                if (controlMode == ControlMode.SPECTATOR) {
                    SpectatorVerticalPad(
                        upContentDesc = stringResource(R.string.viewport_move_up_desc),
                        downContentDesc = stringResource(R.string.viewport_move_down_desc),
                        accentColor = MaterialTheme.colorScheme.tertiary,
                        onVerticalChange = { z -> renderer.setVerticalInput(z) },
                        modifier = Modifier.testTag("vertical_elevation_pad")
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                if (controlMode == ControlMode.PLAY) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        TacticalActionButton(
                            label = "USE",
                            contentDesc = stringResource(R.string.viewport_action_use),
                            accentColor = MaterialTheme.colorScheme.secondary,
                            testTag = "action_use_button",
                            size = 48.dp,
                            onPressedChange = { useHeld = it },
                            onTapPulse = { renderer.queueUsePulse() }
                        )
                        TacticalActionButton(
                            label = "JUMP",
                            contentDesc = stringResource(R.string.viewport_action_jump),
                            accentColor = MaterialTheme.colorScheme.tertiary,
                            testTag = "action_jump_button",
                            size = 48.dp,
                            onPressedChange = { jumpHeld = it },
                            onTapPulse = { renderer.queueJumpPulse() }
                        )
                        TacticalActionButton(
                            label = "FIRE",
                            contentDesc = stringResource(R.string.viewport_action_fire),
                            accentColor = MaterialTheme.colorScheme.error,
                            testTag = "action_fire_button",
                            size = 58.dp,
                            onPressedChange = { fireHeld = it },
                            onTapPulse = { renderer.queueFirePulse() }
                        )
                    }
                }
                VirtualJoystick(
                    label = "LOOK",
                    accentColor = MaterialTheme.colorScheme.secondary,
                    contentDesc = stringResource(R.string.viewport_look_stick_desc),
                    size = if (controlMode == ControlMode.PLAY) 104.dp else 112.dp,
                    modifier = Modifier.testTag("look_joystick"),
                    onVectorChange = { yaw, pitch -> renderer.setLookInput(yaw, pitch) }
                )
            }
        }

        // Minimal Boot & In-Game Menu Overlay
        AnimatedVisibility(
            visible = showMenuOverlay,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.68f))
                    .clickable { showMenuOverlay = false }
                    .padding(20.dp)
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .widthIn(max = 440.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                        .clickable(enabled = false) {}
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.viewport_menu_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = activeWorld?.let {
                                    "${it.levelInfo.title} · ${it.gameInfo.gameClass}"
                                } ?: "LevelInfo: uninitialized · GameInfo: default",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalIconButton(
                            onClick = { showMenuOverlay = false },
                            modifier = Modifier.testTag("close_menu_button")
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.viewport_resume))
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                onBootEntry()
                                showMenuOverlay = false
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("menu_boot_entry_button")
                        ) {
                            Text(stringResource(R.string.viewport_boot_entry))
                        }
                        FilledTonalButton(
                            onClick = {
                                renderer.restartSimulation()
                                renderer.resetCamera()
                                showMenuOverlay = false
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("menu_restart_button")
                        ) {
                            Text(stringResource(R.string.viewport_restart_level))
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { onToggleControlMode() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (controlMode == ControlMode.PLAY) "Switch to Spectator" else "Switch to Play")
                        }
                        OutlinedButton(
                            onClick = onToggleGrid,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (showGrid) Icons.Filled.GridOn else Icons.Filled.GridOff,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (showGrid) "Grid On" else "Grid Off")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                renderer.resetCamera()
                                showMenuOverlay = false
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reset View")
                        }
                        if (bspScene != null) {
                            OutlinedButton(
                                onClick = {
                                    onClearBsp()
                                    showMenuOverlay = false
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Unload Map")
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    Text(
                        text = stringResource(R.string.viewport_boot_log_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "entry.xcm: ${if (bootDiagnostics.entryMapFound) "LOADED" else "MISSING"}  ·  " +
                            "SysPkgs: ${bootDiagnostics.systemPackagesFound.size}  ·  " +
                            "Stubs: ${bootDiagnostics.stubbedClasses.size}  ·  " +
                            "MissingPkgs: ${bootDiagnostics.missingPackages.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    if (bootDiagnostics.warningLines.isNotEmpty()) {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 150.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.6f))
                                .padding(8.dp)
                        ) {
                            items(bootDiagnostics.warningLines.take(24)) { line ->
                                Text(
                                    text = "• $line",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "No missing classes or packages logged.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
