package com.example

import com.example.engine.ActorCategory
import com.example.engine.BspMaterialBatch
import com.example.engine.BspScene
import com.example.engine.ControlMode
import com.example.engine.EnforcerSimulation
import com.example.engine.Ue1ActorLoader
import com.example.engine.Ue1ExportEntry
import com.example.engine.Ue1NameEntry
import com.example.engine.Ue1PackageReport
import com.example.engine.Ue1WorldSnapshot
import com.example.engine.Vec3f
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EnforcerLaunchPathTest {

    private fun buildTestFloorBsp(): BspScene {
        // Large horizontal floor quad at y = 0 facing +Y, spanning [-20..20] in X and Z.
        val verts = floatArrayOf(
            // Tri 1
            -20f, 0f, -20f, 0f, 1f, 0f, 0f, 0f,
            -20f, 0f, 20f, 0f, 1f, 0f, 0f, 1f,
            20f, 0f, 20f, 0f, 1f, 0f, 1f, 1f,
            // Tri 2
            -20f, 0f, -20f, 0f, 1f, 0f, 0f, 0f,
            20f, 0f, 20f, 0f, 1f, 0f, 1f, 1f,
            20f, 0f, -20f, 0f, 1f, 0f, 1f, 0f,
            // Vertical wall at z = -8 blocking straight-ahead plasma shots
            -20f, 0f, -8f, 0f, 0f, 1f, 0f, 0f,
            20f, 0f, -8f, 0f, 0f, 1f, 1f, 0f,
            20f, 8f, -8f, 0f, 0f, 1f, 1f, 1f,
            -20f, 0f, -8f, 0f, 0f, 1f, 0f, 0f,
            20f, 8f, -8f, 0f, 0f, 1f, 1f, 1f,
            -20f, 8f, -8f, 0f, 0f, 1f, 0f, 1f
        )
        return BspScene(
            mapLabel = "Maps/entry.xcm",
            vectorCount = 2,
            pointCount = 8,
            nodeCount = 2,
            surfCount = 2,
            triangleCount = 4,
            boundsMin = Vec3f(-20f, 0f, -20f),
            boundsMax = Vec3f(20f, 8f, 20f),
            boundsCenter = Vec3f(0f, 4f, 0f),
            boundsRadius = 28f,
            batches = listOf(
                BspMaterialBatch(
                    textureKey = "local.floor",
                    textureRef = 0,
                    polyFlags = 0u,
                    masked = false,
                    translucent = false,
                    twoSided = true,
                    interleavedVertices = verts
                )
            )
        )
    }

    @Test
    fun parsesLevelInfoPlacementTriggerAndStubsUnsupportedClasses() {
        val names = listOf(
            "None",
            "Location",
            "Vector",
            "Event",
            "Title",
            "DoorOpenEvent"
        ).mapIndexed { i, n -> Ue1NameEntry(i, n, 0u) }

        fun writeVecProp(out: ByteArrayOutputStream, x: Float, y: Float, z: Float) {
            out.write(1) // Name "Location"
            out.write((10) or (3 shl 4)) // Struct (type=10), size=12 (sizeType=3)
            out.write(2) // Struct name "Vector"
            val bb = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            bb.putFloat(x); bb.putFloat(y); bb.putFloat(z)
            out.write(bb.array())
            out.write(0) // "None"
        }

        val stream = ByteArrayOutputStream()

        // Export 0: LevelInfo0 with Title
        val lvlOff = stream.size()
        stream.write(4) // "Title"
        stream.write(13 or (5 shl 4)) // Str (type=13), sizeType=5 (1-byte length)
        val titleStr = "Enforcer Entry\u0000".toByteArray(Charsets.ISO_8859_1)
        stream.write(titleStr.size + 1)
        stream.write(titleStr.size)
        stream.write(titleStr)
        stream.write(0) // "None"
        val lvlSize = stream.size() - lvlOff

        // Export 1: PlayerStart at UE (128, 64, 32) -> GL (1.0, 0.5, -2.0)
        val psOff = stream.size()
        writeVecProp(stream, 128f, 64f, 32f)
        val psSize = stream.size() - psOff

        // Export 2: Trigger with Location & Event
        val trigOff = stream.size()
        stream.write(3) // "Event"
        stream.write(1 or (0 shl 4)) // Name (type=1), size=1 (sizeType=0)
        stream.write(5) // "DoorOpenEvent"
        writeVecProp(stream, 0f, 0f, 16f)
        val trigSize = stream.size() - trigOff

        // Export 3: Unsupported Enforcer UnrealScript class with corrupted payload -> must stub, not abort
        val stubOff = stream.size()
        stream.write(byteArrayOf(0x7F, 0x7F, 0x7F))
        val stubSize = stream.size() - stubOff

        val pkg = Ue1PackageReport(
            valid = true,
            fileLabel = "Maps/entry.xcm",
            names = names,
            exports = listOf(
                Ue1ExportEntry(0, "LevelInfo", 0, 0, "LevelInfo0", 0u, lvlSize, lvlOff),
                Ue1ExportEntry(1, "PlayerStart", 0, 0, "PlayerStart0", 0u, psSize, psOff),
                Ue1ExportEntry(2, "Trigger", 0, 0, "Trigger0", 0u, trigSize, trigOff),
                Ue1ExportEntry(3, "CustomEnforcerCinema", 0, 0, "Cinema0", 0u, stubSize, stubOff)
            )
        )

        val world = Ue1ActorLoader.loadWorld(stream.toByteArray(), pkg, "Maps/entry.xcm")
        assertEquals("Enforcer Entry", world.levelInfo.title)
        assertTrue(world.diagnostics.entryMapFound)
        assertEquals(1, world.diagnostics.spawnCount)
        assertEquals(1, world.diagnostics.triggerCount)
        assertTrue("Expected unsupported script class to be stubbed", world.diagnostics.stubbedClasses.contains("CustomEnforcerCinema"))

        val ps = world.actors.first { it.category == ActorCategory.PLAYER_START }
        assertEquals(1f, ps.locationGl.x, 1e-3f)
        assertEquals(0.5f, ps.locationGl.y, 1e-3f)
        assertEquals(-2f, ps.locationGl.z, 1e-3f)

        val trig = world.actors.first { it.category == ActorCategory.TRIGGER }
        assertEquals("DoorOpenEvent", trig.event)
        // Default GameInfo is synthesized when absent
        assertTrue(world.actors.any { it.category == ActorCategory.GAME_INFO })
    }

    @Test
    fun fixedTimestepSimHandlesGravityCollisionFireTriggerAndAi() {
        val scene = buildTestFloorBsp()
        val world = Ue1WorldSnapshot(
            levelInfo = com.example.engine.Ue1LevelInfo(title = "Test Entry", mapFile = "Maps/entry.xcm"),
            gameInfo = com.example.engine.Ue1GameInfo(maxHealth = 100, startingAmmo = 20),
            actors = listOf(
                com.example.engine.Ue1ActorRecord(
                    exportIndex = 0,
                    objectName = "PlayerStart0",
                    className = "PlayerStart",
                    category = ActorCategory.PLAYER_START,
                    locationGl = Vec3f(0f, 1.5f, 0f)
                ),
                com.example.engine.Ue1ActorRecord(
                    exportIndex = 1,
                    objectName = "Sectoid0",
                    className = "SectoidPawn",
                    category = ActorCategory.PAWN_ENEMY,
                    locationGl = Vec3f(0f, 0.0f, -5f),
                    collisionRadius = 0.5f,
                    collisionHeight = 1.6f
                ),
                com.example.engine.Ue1ActorRecord(
                    exportIndex = 2,
                    objectName = "Trigger0",
                    className = "Trigger",
                    category = ActorCategory.TRIGGER,
                    locationGl = Vec3f(0f, 0.5f, 0.2f),
                    collisionRadius = 1.5f,
                    collisionHeight = 1.5f,
                    event = "AirlockOpen"
                )
            ),
            diagnostics = com.example.engine.Ue1BootDiagnostics(entryMapFound = true, spawnCount = 1, enemyCount = 1, triggerCount = 1)
        )

        val sim = EnforcerSimulation()
        sim.loadWorld(scene, world)
        assertEquals(1, sim.enemies.size)
        assertEquals(1, sim.triggers.size)

        // Step ~1s so gravity settles player onto the y = 0 BSP floor and trigger activates
        repeat(60) {
            sim.stepFrame(
                rawDt = 1f / 60f,
                moveX = 0f, moveY = 0f,
                lookX = 0f, lookY = 0f,
                fireHeld = false, jumpHeld = false, useHeld = false
            )
        }
        assertTrue("Player should land on BSP floor y=0", sim.player.grounded)
        assertTrue("Player eye Y should stay above floor", sim.player.posY > 0.5f)
        assertTrue("Trigger near spawn should activate", sim.triggers[0].activated)

        // Jump upward and confirm vertical velocity goes positive
        sim.queueJump()
        sim.stepFrame(1f / 60f, 0f, 0f, 0f, 0f, false, false, false)
        assertTrue("Jump impulse should move player upward", sim.player.velY > 0f)

        // Aim directly at enemy and fire 3 plasma shots
        val ammoBefore = sim.player.ammo
        sim.setSpawnPose(0f, 1.15f, 0f, yawDeg = 0f, pitchDeg = 0f)
        repeat(3) {
            sim.queueFire()
            repeat(12) {
                sim.stepFrame(1f / 60f, 0f, 0f, 0f, 0f, false, false, false)
            }
        }
        assertTrue("Ammo should decrement after firing", sim.player.ammo < ammoBefore)
        assertTrue("Enemy should take damage or die from player bolts", sim.enemies[0].health < sim.enemies[0].maxHealth || !sim.enemies[0].alive)

        // Verify HUD snapshot & overlay line buffer export
        val hud = sim.hudSnapshot(ControlMode.PLAY)
        assertEquals(ControlMode.PLAY, hud.controlMode)
        assertFalse(hud.mapTitle.isBlank())
        val lines = sim.buildOverlayLines()
        assertTrue("Overlay lines must be multiples of 7 floats", lines.isNotEmpty() && lines.size % 7 == 0)

        // Confirm raycast hits the vertical wall at z = -8
        val hitDist = sim.raycastWorld(0f, 2f, 0f, 0f, 0f, -1f, 20f)
        assertEquals(8f, hitDist!!, 1e-2f)
    }
}
