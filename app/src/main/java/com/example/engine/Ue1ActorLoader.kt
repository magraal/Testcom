package com.example.engine

import android.content.Context
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

enum class ControlMode(val nativeValue: Int, val label: String) {
    SPECTATOR(0, "SPEC"),
    PLAY(1, "PLAY");

    fun toggle(): ControlMode = if (this == PLAY) SPECTATOR else PLAY
}

enum class ActorCategory {
    LEVEL_INFO,
    GAME_INFO,
    PLAYER_START,
    PAWN_ENEMY,
    WEAPON_PICKUP,
    TRIGGER,
    LIGHT,
    BRUSH,
    MESH_PROP,
    KEYPOINT,
    SOUND_EMITTER,
    STUB_UNSCRIPTED
}

data class Ue1ActorRecord(
    val exportIndex: Int,
    val objectName: String,
    val className: String,
    val category: ActorCategory,
    val locationGl: Vec3f = Vec3f(),
    val rotationYawDeg: Float = 0f,
    val rotationPitchDeg: Float = 0f,
    val rotationRollDeg: Float = 0f,
    val drawScale: Float = 1f,
    val collisionRadius: Float = 0.45f,
    val collisionHeight: Float = 0.9f,
    val meshRef: String = "",
    val brushRef: String = "",
    val textureRef: String = "",
    val tag: String = "",
    val event: String = "",
    val group: String = "",
    val hidden: Boolean = false,
    val collideActors: Boolean = false,
    val blockActors: Boolean = false,
    val collideWorld: Boolean = false,
    val isStubbed: Boolean = false,
    val title: String = "",
    val author: String = "",
    val defaultGameType: String = "",
    val zoneGravityZ: Float? = null
)

data class Ue1LevelInfo(
    val title: String = "Enforcer Entry",
    val author: String = "Unknown",
    val defaultGameType: String = "Enforcer.EnforcerGame",
    val mapFile: String = "",
    val gravityGl: Float = -14.84f, // -950 uu/s^2 * (1/64)
    val timeSeconds: Float = 0f
)

data class Ue1GameInfo(
    val gameClass: String = "Enforcer.EnforcerGame",
    val defaultPlayerClass: String = "Enforcer.EnforcerPlayer",
    val maxHealth: Int = 100,
    val maxArmor: Int = 100,
    val startingAmmo: Int = 60,
    val lives: Int = 3,
    val respawnDelaySec: Float = 2.0f
)

data class Ue1BootDiagnostics(
    val entryMapFound: Boolean = false,
    val entryMapPath: String = "",
    val systemPackagesFound: List<String> = emptyList(),
    val missingPackages: List<String> = emptyList(),
    val missingAssets: List<String> = emptyList(),
    val stubbedClasses: List<String> = emptyList(),
    val actorCount: Int = 0,
    val triggerCount: Int = 0,
    val spawnCount: Int = 0,
    val enemyCount: Int = 0,
    val pickupCount: Int = 0,
    val warningLines: List<String> = emptyList()
)

data class Ue1WorldSnapshot(
    val levelInfo: Ue1LevelInfo,
    val gameInfo: Ue1GameInfo,
    val actors: List<Ue1ActorRecord>,
    val diagnostics: Ue1BootDiagnostics
)

/**
 * Parses placed UE1 v69 actor/object exports (Location, Rotation, Mesh/Brush/Texture refs,
 * Triggers, LevelInfo, GameInfo) with stubbed handlers for unsupported UnrealScript classes
 * so booting X-COM: Enforcer maps never aborts.
 */
object Ue1ActorLoader {

    private const val LOG_TAG = "EnforcerBoot"
    private const val RF_HAS_STACK = 0x02000000u
    private const val MAX_WARNINGS_LOGGED = 48
    private const val UNREAL_ANGLE_TO_DEG = 360f / 65536f

    private val NON_ACTOR_CLASSES = setOf(
        "texture", "palette", "model", "sound", "music", "font", "textbuffer",
        "class", "function", "state", "polys", "mesh", "lodmesh", "const",
        "package", "struct", "structproperty", "byteproperty", "intproperty",
        "floatproperty", "boolproperty", "objectproperty", "nameproperty",
        "strproperty", "arrayproperty", "classproperty", "objectredirect",
        "firetexture", "icetexture", "watertexture", "wavetexture", "wettexture",
        "fractaltexture", "scriptedtexture"
    )

    private val CORE_SYSTEM_PACKAGES = listOf(
        "core.u", "engine.u", "editor.u", "fire.u", "unreali.u",
        "unrealshare.u", "enforcer.u", "xcom.u"
    )

    private fun safeLogW(msg: String) {
        runCatching { Log.w(LOG_TAG, msg) }
    }

    private fun safeLogI(msg: String) {
        runCatching { Log.i(LOG_TAG, msg) }
    }

    private fun ueToGl(x: Float, y: Float, z: Float, scale: Float): Vec3f =
        Vec3f(y * scale, z * scale, -x * scale)

    private fun readF32LE(bytes: ByteArray, offset: Int): Float {
        if (offset < 0 || offset + 4 > bytes.size) return 0f
        return ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).float
    }

    private fun readI32LE(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 4 > bytes.size) return 0
        return ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private fun readObjectRefName(payload: ByteArray, pkg: Ue1PackageReport): String {
        if (payload.isEmpty()) return ""
        val ref = Ue1PackageParser.LittleEndianReader(payload).readCompactIndex() ?: return ""
        return resolveObjectRef(pkg, ref)
    }

    private fun resolveObjectRef(pkg: Ue1PackageReport, ref: Int): String {
        if (ref == 0) return ""
        if (ref > 0) {
            val exp = pkg.exports.getOrNull(ref - 1) ?: return "Export#$ref"
            return exp.objectName
        }
        val imp = pkg.imports.getOrNull(-ref - 1) ?: return "Import#${-ref}"
        var outerPkg = ""
        var outer = imp.packageRef
        var guard = 0
        while (outer < 0 && guard++ < 8) {
            val oImp = pkg.imports.getOrNull(-outer - 1) ?: break
            if (oImp.packageRef == 0 || oImp.className.equals("Package", ignoreCase = true)) {
                outerPkg = oImp.objectName
                if (oImp.packageRef == 0) break
            }
            outer = oImp.packageRef
        }
        return if (outerPkg.isNotEmpty()) "$outerPkg.${imp.objectName}" else imp.objectName
    }

    private fun readNameRef(payload: ByteArray, pkg: Ue1PackageReport): String {
        if (payload.isEmpty()) return ""
        val idx = Ue1PackageParser.LittleEndianReader(payload).readCompactIndex() ?: return ""
        return pkg.names.getOrNull(idx)?.name ?: ""
    }

    private fun readStrProp(payload: ByteArray): String {
        if (payload.isEmpty()) return ""
        val reader = Ue1PackageParser.LittleEndianReader(payload)
        val len = reader.readCompactIndex() ?: return ""
        if (len == 0) return ""
        if (len > 0) {
            val raw = reader.readBytes(len.coerceAtMost(reader.remaining))
            return String(raw, Charsets.ISO_8859_1).trimEnd('\u0000')
        }
        val charCount = -len
        val byteCount = (charCount * 2).coerceAtMost(reader.remaining)
        val raw = reader.readBytes(byteCount)
        return String(raw, Charsets.UTF_16LE).trimEnd('\u0000')
    }

    fun classifyActor(className: String, objectName: String): ActorCategory {
        val c = className.lowercase(Locale.ROOT)
        val n = objectName.lowercase(Locale.ROOT)
        return when {
            c == "levelinfo" || n.startsWith("levelinfo") -> ActorCategory.LEVEL_INFO
            c == "gameinfo" || c.endsWith("gameinfo") || c.contains("enforcergame") -> ActorCategory.GAME_INFO
            c == "playerstart" || c.contains("spawnpoint") || n.startsWith("playerstart") -> ActorCategory.PLAYER_START
            c.contains("trigger") || c == "counter" || c == "dispatcher" || c.contains("mover") ||
                c.contains("switch") || c.contains("button") -> ActorCategory.TRIGGER
            c.contains("weapon") || c.contains("pickup") || c.contains("medkit") ||
                c.contains("health") || c.contains("armor") || c.contains("ammo") ||
                c.contains("inventory") || c.contains("powerup") -> ActorCategory.WEAPON_PICKUP
            c.contains("pawn") || c.contains("alien") || c.contains("sectoid") ||
                c.contains("muton") || c.contains("snakeman") || c.contains("ethereal") ||
                c.contains("drone") || c.contains("turret") || c.contains("enemy") ||
                c.contains("bot") || c.contains("monster") || c.contains("boss") ||
                c.contains("creature") || c.contains("trooper") -> ActorCategory.PAWN_ENEMY
            c == "light" || c.contains("spotlight") || c.contains("sunlight") -> ActorCategory.LIGHT
            c == "brush" || c.contains("brush") -> ActorCategory.BRUSH
            c.contains("keypoint") || c.contains("pathnode") || c.contains("interpolationpoint") ||
                c.contains("ambientsound") -> if (c.contains("sound")) ActorCategory.SOUND_EMITTER else ActorCategory.KEYPOINT
            c.contains("sound") -> ActorCategory.SOUND_EMITTER
            c.contains("decoration") || c.contains("prop") || c.contains("static") ||
                c.contains("actor") || c.contains("crate") || c.contains("barrel") -> ActorCategory.MESH_PROP
            else -> ActorCategory.STUB_UNSCRIPTED
        }
    }

    /**
     * Parses all placed actors from a UE1 v69 map package, creates LevelInfo & default GameInfo,
     * stubs unsupported UnrealScript classes without aborting, and logs missing assets/packages.
     */
    fun loadWorld(
        rawBytes: ByteArray?,
        pkg: Ue1PackageReport?,
        mapLabel: String,
        vfs: Ue1Vfs? = null,
        referencedPackages: List<String> = emptyList(),
        boundsCenter: Vec3f = Vec3f(),
        worldScale: Float = 1f / 64f,
        entryMapFound: Boolean = mapLabel.contains("entry", ignoreCase = true)
    ): Ue1WorldSnapshot {
        if (rawBytes == null || pkg == null || !pkg.valid) {
            return defaultWorld(
                mapLabel = mapLabel,
                vfs = vfs,
                referencedPackages = referencedPackages,
                boundsCenter = boundsCenter,
                entryMapFound = entryMapFound
            )
        }

        val actors = ArrayList<Ue1ActorRecord>()
        val stubbedClasses = LinkedHashSet<String>()
        val missingAssets = LinkedHashSet<String>()
        val warningLines = ArrayList<String>()

        fun warn(line: String) {
            if (warningLines.size < 128) warningLines += line
            if (warningLines.size <= MAX_WARNINGS_LOGGED) {
                safeLogW("[$mapLabel] $line")
            }
        }

        for (exp in pkg.exports) {
            val classLower = exp.classLabel.lowercase(Locale.ROOT)
            if (classLower in NON_ACTOR_CLASSES) continue
            if (exp.serialOffset < 0 || exp.serialSize < 0) continue

            val category = classifyActor(exp.classLabel, exp.objectName)
            var isStubbed = category == ActorCategory.STUB_UNSCRIPTED

            var location = Vec3f()
            var yawDeg = 0f
            var pitchDeg = 0f
            var rollDeg = 0f
            var drawScale = 1f
            var colRadius = 0.45f
            var colHeight = 0.90f
            var meshRef = ""
            var brushRef = ""
            var textureRef = ""
            var tag = ""
            var event = ""
            var group = ""
            var hidden = false
            var collideActors = false
            var blockActors = false
            var collideWorld = false
            var title = ""
            var author = ""
            var defaultGameType = ""
            var zoneGravityZ: Float? = null

            val end = exp.serialOffset + exp.serialSize
            if (exp.serialSize > 0 && end <= rawBytes.size) {
                val slice = rawBytes.copyOfRange(exp.serialOffset, end)
                val reader = Ue1PackageParser.LittleEndianReader(slice)
                var headerOk = true
                if ((exp.objectFlags and RF_HAS_STACK) != 0u) {
                    val node = reader.readCompactIndex()
                    val frame = reader.readCompactIndex()
                    if (node == null || frame == null || reader.remaining < 12) {
                        headerOk = false
                    } else {
                        reader.readU32()
                        reader.readU32()
                        reader.readI32()
                        if (node != 0 && reader.readCompactIndex() == null) headerOk = false
                    }
                }
                val props = if (headerOk) Ue1BspParser.parseTaggedProperties(reader, pkg) else null
                if (props == null) {
                    // Unsupported/custom Enforcer script layout: keep a stubbed actor record instead of aborting.
                    isStubbed = true
                    if (stubbedClasses.add(exp.classLabel)) {
                        warn("Stubbed unsupported script class '${exp.classLabel}' (sample=${exp.objectName})")
                    }
                } else {
                    props["location"]?.let { p ->
                        if (p.payload.size >= 12) {
                            location = ueToGl(
                                readF32LE(p.payload, 0),
                                readF32LE(p.payload, 4),
                                readF32LE(p.payload, 8),
                                worldScale
                            )
                        }
                    }
                    props["rotation"]?.let { p ->
                        if (p.payload.size >= 12) {
                            pitchDeg = readI32LE(p.payload, 0) * UNREAL_ANGLE_TO_DEG
                            yawDeg = readI32LE(p.payload, 4) * UNREAL_ANGLE_TO_DEG
                            rollDeg = readI32LE(p.payload, 8) * UNREAL_ANGLE_TO_DEG
                        }
                    }
                    props["drawscale"]?.let { p ->
                        if (p.payload.size >= 4) {
                            val s = readF32LE(p.payload, 0)
                            if (s.isFinite() && s > 0.01f && s < 64f) drawScale = s
                        }
                    }
                    props["collisionradius"]?.let { p ->
                        if (p.payload.size >= 4) {
                            val r = readF32LE(p.payload, 0) * worldScale
                            if (r.isFinite() && r in 0.05f..32f) colRadius = r
                        }
                    }
                    props["collisionheight"]?.let { p ->
                        if (p.payload.size >= 4) {
                            val h = readF32LE(p.payload, 0) * worldScale
                            if (h.isFinite() && h in 0.05f..32f) colHeight = h
                        }
                    }
                    props["mesh"]?.let { meshRef = readObjectRefName(it.payload, pkg) }
                    props["brush"]?.let { brushRef = readObjectRefName(it.payload, pkg) }
                    props["texture"]?.let { textureRef = readObjectRefName(it.payload, pkg) }
                    props["tag"]?.let { tag = readNameRef(it.payload, pkg) }
                    props["event"]?.let { event = readNameRef(it.payload, pkg) }
                    props["group"]?.let { group = readNameRef(it.payload, pkg) }
                    props["bhidden"]?.let { hidden = it.boolValue }
                    props["bcollideactors"]?.let { collideActors = it.boolValue }
                    props["bblockactors"]?.let { blockActors = it.boolValue }
                    props["bcollideworld"]?.let { collideWorld = it.boolValue }
                    props["title"]?.let { title = readStrProp(it.payload) }
                    props["author"]?.let { author = readStrProp(it.payload) }
                    props["defaultgametype"]?.let { p ->
                        defaultGameType = if (p.type == 13) readStrProp(p.payload) else readObjectRefName(p.payload, pkg)
                    }
                    props["zonegravity"]?.let { p ->
                        if (p.payload.size >= 12) {
                            val gz = readF32LE(p.payload, 8) * worldScale
                            if (gz.isFinite() && gz < 0f && gz > -200f) zoneGravityZ = gz
                        }
                    }
                }
            } else {
                isStubbed = true
                stubbedClasses.add(exp.classLabel)
            }

            if (isStubbed && stubbedClasses.add(exp.classLabel)) {
                warn("Stubbed script class '${exp.classLabel}' (no native handler)")
            }

            if (vfs != null) {
                if (meshRef.contains('.')) {
                    val pkgName = meshRef.substringBefore('.').lowercase(Locale.ROOT)
                    if (resolvePackageEntry(vfs, pkgName) == null && missingAssets.add("mesh:$meshRef")) {
                        warn("Missing mesh package for '$meshRef'")
                    }
                }
                if (textureRef.contains('.')) {
                    val pkgName = textureRef.substringBefore('.').lowercase(Locale.ROOT)
                    if (pkgName != "local" && resolvePackageEntry(vfs, pkgName) == null && missingAssets.add("tex:$textureRef")) {
                        warn("Missing texture package for '$textureRef'")
                    }
                }
            }

            actors += Ue1ActorRecord(
                exportIndex = exp.index,
                objectName = exp.objectName,
                className = exp.classLabel,
                category = category,
                locationGl = location,
                rotationYawDeg = yawDeg,
                rotationPitchDeg = pitchDeg,
                rotationRollDeg = rollDeg,
                drawScale = drawScale,
                collisionRadius = colRadius,
                collisionHeight = colHeight,
                meshRef = meshRef,
                brushRef = brushRef,
                textureRef = textureRef,
                tag = tag,
                event = event,
                group = group,
                hidden = hidden,
                collideActors = collideActors,
                blockActors = blockActors,
                collideWorld = collideWorld,
                isStubbed = isStubbed,
                title = title,
                author = author,
                defaultGameType = defaultGameType,
                zoneGravityZ = zoneGravityZ
            )
        }

        val levelActor = actors.firstOrNull { it.category == ActorCategory.LEVEL_INFO }
        val gameActor = actors.firstOrNull { it.category == ActorCategory.GAME_INFO }

        val levelInfo = Ue1LevelInfo(
            title = levelActor?.title?.ifBlank { null }
                ?: mapLabel.substringAfterLast('/').substringBeforeLast('.').ifBlank { "Enforcer Entry" },
            author = levelActor?.author?.ifBlank { null } ?: "MicroProse / UE1",
            defaultGameType = levelActor?.defaultGameType?.ifBlank { null }
                ?: gameActor?.className?.ifBlank { null }
                ?: "Enforcer.EnforcerGame",
            mapFile = mapLabel,
            gravityGl = levelActor?.zoneGravityZ ?: -14.84f,
            timeSeconds = 0f
        )

        val gameInfo = Ue1GameInfo(
            gameClass = gameActor?.className?.ifBlank { null } ?: levelInfo.defaultGameType,
            defaultPlayerClass = "Enforcer.EnforcerPlayer",
            maxHealth = 100,
            maxArmor = 100,
            startingAmmo = 60,
            lives = 3,
            respawnDelaySec = 2.0f
        )

        // Ensure LevelInfo and default GameInfo actors exist in the world table
        if (levelActor == null) {
            actors.add(
                0,
                Ue1ActorRecord(
                    exportIndex = -1,
                    objectName = "LevelInfo0",
                    className = "LevelInfo",
                    category = ActorCategory.LEVEL_INFO,
                    locationGl = boundsCenter,
                    title = levelInfo.title,
                    author = levelInfo.author,
                    defaultGameType = levelInfo.defaultGameType,
                    zoneGravityZ = levelInfo.gravityGl
                )
            )
        }
        if (gameActor == null) {
            actors.add(
                1.coerceAtMost(actors.size),
                Ue1ActorRecord(
                    exportIndex = -2,
                    objectName = "DefaultGameInfo",
                    className = "GameInfo",
                    category = ActorCategory.GAME_INFO,
                    locationGl = boundsCenter,
                    defaultGameType = gameInfo.gameClass
                )
            )
        }

        val (sysFound, missingPkgs) = checkPackages(vfs, pkg, referencedPackages, ::warn)

        val diagnostics = Ue1BootDiagnostics(
            entryMapFound = entryMapFound,
            entryMapPath = if (entryMapFound) mapLabel else "",
            systemPackagesFound = sysFound,
            missingPackages = missingPkgs,
            missingAssets = missingAssets.toList(),
            stubbedClasses = stubbedClasses.toList(),
            actorCount = actors.size,
            triggerCount = actors.count { it.category == ActorCategory.TRIGGER },
            spawnCount = actors.count { it.category == ActorCategory.PLAYER_START },
            enemyCount = actors.count { it.category == ActorCategory.PAWN_ENEMY },
            pickupCount = actors.count { it.category == ActorCategory.WEAPON_PICKUP },
            warningLines = warningLines
        )

        safeLogI(
            "Boot world '$mapLabel': title='${levelInfo.title}' game='${gameInfo.gameClass}' " +
                "actors=${diagnostics.actorCount} spawns=${diagnostics.spawnCount} " +
                "enemies=${diagnostics.enemyCount} triggers=${diagnostics.triggerCount} " +
                "stubs=${diagnostics.stubbedClasses.size} missingPkgs=${diagnostics.missingPackages.size}"
        )

        return Ue1WorldSnapshot(levelInfo, gameInfo, actors, diagnostics)
    }

    fun defaultWorld(
        mapLabel: String,
        vfs: Ue1Vfs? = null,
        referencedPackages: List<String> = emptyList(),
        boundsCenter: Vec3f = Vec3f(),
        entryMapFound: Boolean = false
    ): Ue1WorldSnapshot {
        val warningLines = ArrayList<String>()
        fun warn(line: String) {
            if (warningLines.size < 128) warningLines += line
            safeLogW("[$mapLabel] $line")
        }

        val title = mapLabel.substringAfterLast('/').substringBeforeLast('.').ifBlank { "Enforcer Entry" }
        val levelInfo = Ue1LevelInfo(title = title, mapFile = mapLabel)
        val gameInfo = Ue1GameInfo()
        val actors = listOf(
            Ue1ActorRecord(
                exportIndex = -1,
                objectName = "LevelInfo0",
                className = "LevelInfo",
                category = ActorCategory.LEVEL_INFO,
                locationGl = boundsCenter,
                title = levelInfo.title,
                defaultGameType = gameInfo.gameClass,
                zoneGravityZ = levelInfo.gravityGl
            ),
            Ue1ActorRecord(
                exportIndex = -2,
                objectName = "DefaultGameInfo",
                className = "GameInfo",
                category = ActorCategory.GAME_INFO,
                locationGl = boundsCenter,
                defaultGameType = gameInfo.gameClass
            )
        )
        val (sysFound, missingPkgs) = checkPackages(vfs, null, referencedPackages, ::warn)
        return Ue1WorldSnapshot(
            levelInfo = levelInfo,
            gameInfo = gameInfo,
            actors = actors,
            diagnostics = Ue1BootDiagnostics(
                entryMapFound = entryMapFound,
                entryMapPath = if (entryMapFound) mapLabel else "",
                systemPackagesFound = sysFound,
                missingPackages = missingPkgs,
                actorCount = actors.size,
                warningLines = warningLines
            )
        )
    }

    private fun resolvePackageEntry(vfs: Ue1Vfs, pkgName: String): VfsEntry? {
        val lower = pkgName.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty() || lower == "local") return null
        return vfs.resolve("System/$lower.u")
            ?: vfs.resolve("$lower.u")
            ?: vfs.resolve("Textures/$lower.utx")
            ?: vfs.resolve("$lower.utx")
            ?: vfs.resolve("Sounds/$lower.uax")
            ?: vfs.resolve("Music/$lower.umx")
            ?: vfs.resolve("Maps/$lower.xcm")
            ?: vfs.resolve("Maps/$lower.unr")
    }

    private fun checkPackages(
        vfs: Ue1Vfs?,
        pkg: Ue1PackageReport?,
        referencedPackages: List<String>,
        warn: (String) -> Unit
    ): Pair<List<String>, List<String>> {
        if (vfs == null) return emptyList<String>() to emptyList()

        val sysFound = ArrayList<String>()
        for (fileName in CORE_SYSTEM_PACKAGES) {
            val found = vfs.resolve("System/$fileName") ?: vfs.resolve(fileName)
            if (found != null) sysFound += found.virtualPath
        }

        val wanted = LinkedHashSet<String>()
        for (r in referencedPackages) {
            val clean = r.trim().lowercase(Locale.ROOT)
            if (clean.isNotEmpty() && clean != "local") wanted += clean
        }
        pkg?.imports?.forEach { imp ->
            if (imp.packageRef == 0 || imp.className.equals("Package", ignoreCase = true)) {
                val clean = imp.objectName.trim().lowercase(Locale.ROOT)
                if (clean.isNotEmpty() && clean != "core" && clean != "engine" && clean != "none") {
                    wanted += clean
                }
            }
        }

        val missing = ArrayList<String>()
        for (pkgName in wanted) {
            if (resolvePackageEntry(vfs, pkgName) == null) {
                missing += pkgName
                warn("Missing referenced package '$pkgName' in SAF/VFS tree")
            }
        }
        return sysFound to missing
    }
}
