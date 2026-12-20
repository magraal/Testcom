package com.example.engine

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class SimHudSnapshot(
    val controlMode: ControlMode = ControlMode.PLAY,
    val health: Int = 100,
    val maxHealth: Int = 100,
    val armor: Int = 0,
    val maxArmor: Int = 100,
    val ammo: Int = 60,
    val maxAmmo: Int = 120,
    val score: Int = 0,
    val aliveEnemies: Int = 0,
    val totalEnemies: Int = 0,
    val triggersActivated: Int = 0,
    val totalTriggers: Int = 0,
    val grounded: Boolean = false,
    val muzzleFlash: Float = 0f,
    val damageFlash: Float = 0f,
    val recoilKick: Float = 0f,
    val activeMessage: String = "",
    val mapTitle: String = "",
    val gameClass: String = "",
    val fixedTicks: Long = 0L
)

enum class PickupKind { HEALTH, ARMOR, AMMO, WEAPON }

data class CollisionTri(
    val ax: Float, val ay: Float, val az: Float,
    val bx: Float, val by: Float, val bz: Float,
    val cx: Float, val cy: Float, val cz: Float,
    val nx: Float, val ny: Float, val nz: Float,
    val minX: Float, val maxX: Float,
    val minY: Float, val maxY: Float,
    val minZ: Float, val maxZ: Float
)

data class PlayerPawnState(
    var posX: Float = 0f,
    var posY: Float = 2f,
    var posZ: Float = 6f,
    var velX: Float = 0f,
    var velY: Float = 0f,
    var velZ: Float = 0f,
    var yawDeg: Float = 0f,
    var pitchDeg: Float = 0f,
    var radius: Float = 0.42f,
    var eyeHeight: Float = 1.05f,
    var footHeight: Float = 1.15f,
    var grounded: Boolean = false,
    var coyoteTimer: Float = 0f,
    var health: Int = 100,
    var maxHealth: Int = 100,
    var armor: Int = 25,
    var maxArmor: Int = 100,
    var ammo: Int = 60,
    var maxAmmo: Int = 120,
    var score: Int = 0,
    var fireCooldown: Float = 0f,
    var muzzleFlash: Float = 0f,
    var damageFlash: Float = 0f,
    var recoilKick: Float = 0f
)

data class SimEnemy(
    val id: Int,
    val name: String,
    val className: String,
    var x: Float,
    var y: Float,
    var z: Float,
    val originX: Float,
    val originZ: Float,
    var yawDeg: Float,
    val radius: Float,
    val height: Float,
    var health: Int = 60,
    val maxHealth: Int = 60,
    val speed: Float = 2.6f,
    var fireCooldown: Float = 1.5f,
    var hitFlash: Float = 0f,
    var patrolPhase: Float = 0f,
    var alive: Boolean = true
)

data class SimPickup(
    val id: Int,
    val name: String,
    val kind: PickupKind,
    val x: Float,
    val y: Float,
    val z: Float,
    var active: Boolean = true,
    var respawnTimer: Float = 0f
)

data class SimTrigger(
    val id: Int,
    val name: String,
    val tag: String,
    val event: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val radius: Float,
    val height: Float,
    var activated: Boolean = false,
    var pulseTimer: Float = 0f
)

data class SimProjectile(
    var x: Float,
    var y: Float,
    var z: Float,
    val vx: Float,
    val vy: Float,
    val vz: Float,
    val fromPlayer: Boolean,
    var life: Float,
    val damage: Int
)

data class SimSpark(
    val x: Float,
    val y: Float,
    val z: Float,
    var life: Float,
    val maxLife: Float,
    val isEnemyHit: Boolean
)

/**
 * Fixed-timestep (60 Hz) gameplay simulation for X-COM: Enforcer:
 * - Real BSP triangle collision (floor grounding, slope climb, wall slide, projectile raycasts)
 * - Gravity, jump impulse & coyote time
 * - Player pawn spawning from PlayerStart (or safe elevated level bounds)
 * - Weapon fire (plasma projectiles, ammo, muzzle flash, recoil, impact sparks)
 * - Basic AI ticks (patrol, LOS check, turn, advance, plasma fire)
 * - Triggers (USE action / proximity) and weapon/health/armor/ammo pickups
 */
class EnforcerSimulation {

    var player = PlayerPawnState()
        private set
    val enemies = ArrayList<SimEnemy>()
    val pickups = ArrayList<SimPickup>()
    val triggers = ArrayList<SimTrigger>()
    val projectiles = ArrayList<SimProjectile>()
    val sparks = ArrayList<SimSpark>()
    var spawnMarkers = ArrayList<Vec3f>()
        private set

    var levelInfo: Ue1LevelInfo = Ue1LevelInfo()
        private set
    var gameInfo: Ue1GameInfo = Ue1GameInfo()
        private set

    private var collisionTris: List<CollisionTri> = emptyList()
    private var boundsMin = Vec3f(-20f, -2f, -20f)
    private var boundsMax = Vec3f(20f, 12f, 20f)
    private var boundsCenter = Vec3f(0f, 2f, 0f)
    private var hasWorldGeometry = false

    private var accumulator = 0f
    private var activeMessage = ""
    private var messageTimer = 0f
    private var elapsedTime = 0f
    private var fireQueued = false
    private var jumpQueued = false
    private var useQueued = false
    var fixedTickCount = 0L
        private set

    private var loadedScene: BspScene? = null
    private var loadedWorld: Ue1WorldSnapshot? = null

    fun loadWorld(scene: BspScene?, world: Ue1WorldSnapshot?) {
        loadedScene = scene
        loadedWorld = world
        rebuildCollision(scene)
        resetSimulation()
    }

    fun clearWorld() {
        loadedScene = null
        loadedWorld = null
        collisionTris = emptyList()
        hasWorldGeometry = false
        enemies.clear()
        pickups.clear()
        triggers.clear()
        projectiles.clear()
        sparks.clear()
        spawnMarkers.clear()
        levelInfo = Ue1LevelInfo()
        gameInfo = Ue1GameInfo()
        boundsMin = Vec3f(-20f, -2f, -20f)
        boundsMax = Vec3f(20f, 12f, 20f)
        boundsCenter = Vec3f(0f, 2f, 0f)
        player = PlayerPawnState(posX = 0f, posY = 1.6f, posZ = 6f)
        accumulator = 0f
        fixedTickCount = 0L
        activeMessage = ""
        messageTimer = 0f
    }

    fun resetSimulation() {
        val world = loadedWorld
        levelInfo = world?.levelInfo ?: Ue1LevelInfo()
        gameInfo = world?.gameInfo ?: Ue1GameInfo()

        enemies.clear()
        pickups.clear()
        triggers.clear()
        projectiles.clear()
        sparks.clear()
        spawnMarkers.clear()
        accumulator = 0f
        elapsedTime = 0f
        fireQueued = false
        jumpQueued = false
        useQueued = false
        fixedTickCount = 0L

        var startPos = Vec3f(boundsCenter.x, boundsMin.y + 3.2f, boundsCenter.z + 2.0f)
        var startYaw = 0f
        var foundPlayerStart = false

        val actors = world?.actors.orEmpty()
        var nextId = 1
        for (actor in actors) {
            when (actor.category) {
                ActorCategory.PLAYER_START -> {
                    spawnMarkers += actor.locationGl
                    if (!foundPlayerStart) {
                        foundPlayerStart = true
                        startPos = Vec3f(
                            actor.locationGl.x,
                            actor.locationGl.y + 1.25f,
                            actor.locationGl.z
                        )
                        startYaw = actor.rotationYawDeg
                    }
                }
                ActorCategory.PAWN_ENEMY -> {
                    enemies += SimEnemy(
                        id = nextId++,
                        name = actor.objectName,
                        className = actor.className,
                        x = actor.locationGl.x,
                        y = actor.locationGl.y + 0.9f,
                        z = actor.locationGl.z,
                        originX = actor.locationGl.x,
                        originZ = actor.locationGl.z,
                        yawDeg = actor.rotationYawDeg,
                        radius = actor.collisionRadius.coerceIn(0.32f, 1.4f),
                        height = actor.collisionHeight.coerceIn(0.6f, 2.2f),
                        health = 60,
                        maxHealth = 60,
                        fireCooldown = 1.2f + (nextId % 5) * 0.45f,
                        patrolPhase = nextId * 1.1f
                    )
                }
                ActorCategory.WEAPON_PICKUP -> {
                    val lower = (actor.className + " " + actor.objectName).lowercase()
                    val kind = when {
                        lower.contains("health") || lower.contains("med") -> PickupKind.HEALTH
                        lower.contains("armor") || lower.contains("shield") -> PickupKind.ARMOR
                        lower.contains("ammo") || lower.contains("cell") -> PickupKind.AMMO
                        else -> PickupKind.WEAPON
                    }
                    pickups += SimPickup(
                        id = nextId++,
                        name = actor.objectName,
                        kind = kind,
                        x = actor.locationGl.x,
                        y = actor.locationGl.y + 0.4f,
                        z = actor.locationGl.z
                    )
                }
                ActorCategory.TRIGGER -> {
                    triggers += SimTrigger(
                        id = nextId++,
                        name = actor.objectName,
                        tag = actor.tag,
                        event = actor.event.ifBlank { actor.objectName },
                        x = actor.locationGl.x,
                        y = actor.locationGl.y,
                        z = actor.locationGl.z,
                        radius = actor.collisionRadius.coerceIn(0.8f, 4.0f),
                        height = actor.collisionHeight.coerceIn(0.8f, 4.0f)
                    )
                }
                else -> Unit
            }
        }

        // If no explicit PlayerStart actor was found, raycast straight down from bounds center onto BSP floor
        if (!foundPlayerStart && hasWorldGeometry) {
            val hitDist = raycastWorld(
                boundsCenter.x, boundsMax.y + 2f, boundsCenter.z,
                0f, -1f, 0f,
                (boundsMax.y - boundsMin.y) + 8f
            )
            if (hitDist != null) {
                startPos = Vec3f(boundsCenter.x, (boundsMax.y + 2f) - hitDist + 1.35f, boundsCenter.z)
            }
        }

        player = PlayerPawnState(
            posX = startPos.x,
            posY = startPos.y,
            posZ = startPos.z,
            yawDeg = startYaw,
            pitchDeg = 0f,
            health = gameInfo.maxHealth,
            maxHealth = gameInfo.maxHealth,
            armor = 25,
            maxArmor = gameInfo.maxArmor,
            ammo = gameInfo.startingAmmo,
            maxAmmo = gameInfo.startingAmmo * 2
        )

        showMessage(
            if (foundPlayerStart) "Spawned at PlayerStart" else "Spawned at ${levelInfo.title}"
        )
    }

    fun queueFire() {
        fireQueued = true
    }

    fun queueJump() {
        jumpQueued = true
    }

    fun queueUse() {
        useQueued = true
    }

    fun setSpawnPose(posX: Float, posY: Float, posZ: Float, yawDeg: Float, pitchDeg: Float) {
        player.posX = posX
        player.posY = posY
        player.posZ = posZ
        player.yawDeg = yawDeg
        player.pitchDeg = pitchDeg.coerceIn(-89f, 89f)
        player.velX = 0f
        player.velY = 0f
        player.velZ = 0f
    }

    private fun showMessage(msg: String) {
        activeMessage = msg
        messageTimer = 2.6f
    }

    private fun rebuildCollision(scene: BspScene?) {
        if (scene == null || scene.batches.isEmpty()) {
            collisionTris = emptyList()
            hasWorldGeometry = false
            return
        }
        boundsMin = scene.boundsMin
        boundsMax = scene.boundsMax
        boundsCenter = scene.boundsCenter

        val tris = ArrayList<CollisionTri>(min(scene.triangleCount, MAX_COLLISION_TRIS))
        outer@ for (batch in scene.batches) {
            if (batch.translucent && batch.modulated) continue
            val data = batch.interleavedVertices
            val count = data.size / 8
            var i = 0
            while (i + 2 < count) {
                if (tris.size >= MAX_COLLISION_TRIS) break@outer
                val o0 = i * 8
                val o1 = (i + 1) * 8
                val o2 = (i + 2) * 8
                val ax = data[o0]; val ay = data[o0 + 1]; val az = data[o0 + 2]
                val bx = data[o1]; val by = data[o1 + 1]; val bz = data[o1 + 2]
                val cx = data[o2]; val cy = data[o2 + 1]; val cz = data[o2 + 2]

                val e1x = bx - ax; val e1y = by - ay; val e1z = bz - az
                val e2x = cx - ax; val e2y = cy - ay; val e2z = cz - az
                val nx = e1y * e2z - e1z * e2y
                val ny = e1z * e2x - e1x * e2z
                val nz = e1x * e2y - e1y * e2x
                val len = sqrt(nx * nx + ny * ny + nz * nz)
                if (len > 1e-4f) {
                    tris += CollisionTri(
                        ax, ay, az, bx, by, bz, cx, cy, cz,
                        nx / len, ny / len, nz / len,
                        min(ax, min(bx, cx)), max(ax, max(bx, cx)),
                        min(ay, min(by, cy)), max(ay, max(by, cy)),
                        min(az, min(bz, cz)), max(az, max(bz, cz))
                    )
                }
                i += 3
            }
        }
        collisionTris = tris
        hasWorldGeometry = tris.isNotEmpty()
    }

    /**
     * Advances the fixed-timestep 60 Hz simulation accumulator.
     */
    fun stepFrame(
        rawDt: Float,
        moveX: Float,
        moveY: Float,
        lookX: Float,
        lookY: Float,
        fireHeld: Boolean,
        jumpHeld: Boolean,
        useHeld: Boolean,
        speedMultiplier: Float = 1f
    ) {
        val clampedDt = rawDt.coerceIn(0f, MAX_FRAME_DT)
        // Smooth camera yaw/pitch every rendered frame for crisp touch look response.
        var nextYaw = player.yawDeg + lookX.coerceIn(-1f, 1f) * 105f * clampedDt
        while (nextYaw > 180f) nextYaw -= 360f
        while (nextYaw <= -180f) nextYaw += 360f
        player.yawDeg = nextYaw
        player.pitchDeg = (player.pitchDeg + lookY.coerceIn(-1f, 1f) * 88f * clampedDt).coerceIn(-89f, 89f)

        accumulator += clampedDt
        var substeps = 0
        while (accumulator >= FIXED_DT && substeps < MAX_SUBSTEPS) {
            fixedTick(
                dt = FIXED_DT,
                moveX = moveX.coerceIn(-1f, 1f),
                moveY = moveY.coerceIn(-1f, 1f),
                fireActive = fireHeld || fireQueued,
                jumpActive = jumpHeld || jumpQueued,
                useActive = useHeld || useQueued,
                speedMultiplier = speedMultiplier.coerceIn(0.5f, 3f)
            )
            fireQueued = false
            jumpQueued = false
            useQueued = false
            accumulator -= FIXED_DT
            substeps++
            fixedTickCount++
        }
    }

    private fun fixedTick(
        dt: Float,
        moveX: Float,
        moveY: Float,
        fireActive: Boolean,
        jumpActive: Boolean,
        useActive: Boolean,
        speedMultiplier: Float
    ) {
        elapsedTime += dt
        if (messageTimer > 0f) {
            messageTimer = (messageTimer - dt).coerceAtLeast(0f)
            if (messageTimer == 0f) activeMessage = ""
        }
        player.fireCooldown = (player.fireCooldown - dt).coerceAtLeast(0f)
        player.muzzleFlash = (player.muzzleFlash - dt * 8f).coerceAtLeast(0f)
        player.damageFlash = (player.damageFlash - dt * 3.5f).coerceAtLeast(0f)
        player.recoilKick = (player.recoilKick - dt * 6f).coerceAtLeast(0f)
        player.coyoteTimer = if (player.grounded) 0.12f else (player.coyoteTimer - dt).coerceAtLeast(0f)

        // 1. Horizontal player movement relative to yaw
        val yawRad = Math.toRadians(player.yawDeg.toDouble()).toFloat()
        val sinY = sin(yawRad)
        val cosY = cos(yawRad)
        val moveSpeed = BASE_WALK_SPEED * speedMultiplier
        val wishX = (cosY * moveX + sinY * moveY) * moveSpeed
        val wishZ = (sinY * moveX - cosY * moveY) * moveSpeed
        val accel = if (player.grounded) 14f else 4.5f
        val blend = (accel * dt).coerceIn(0f, 1f)
        player.velX += (wishX - player.velX) * blend
        player.velZ += (wishZ - player.velZ) * blend

        // 2. Jump & gravity
        if (jumpActive && player.coyoteTimer > 0f) {
            player.velY = JUMP_VELOCITY
            player.grounded = false
            player.coyoteTimer = 0f
        }
        player.velY += levelInfo.gravityGl * dt
        player.velY = player.velY.coerceAtLeast(-42f)

        // 3. Integrate & collide against BSP world
        player.posX += player.velX * dt
        player.posY += player.velY * dt
        player.posZ += player.velZ * dt
        resolvePlayerWorldCollision()

        // 4. Weapon fire
        if (fireActive && player.fireCooldown <= 0f) {
            firePlayerWeapon()
        }

        // 5. Triggers (USE or close proximity)
        for (trig in triggers) {
            if (trig.pulseTimer > 0f) trig.pulseTimer = (trig.pulseTimer - dt).coerceAtLeast(0f)
            val dx = player.posX - trig.x
            val dy = (player.posY - 0.4f) - trig.y
            val dz = player.posZ - trig.z
            val distSq = dx * dx + dz * dz
            val inRange = distSq <= (trig.radius + 1.1f) * (trig.radius + 1.1f) && kotlin.math.abs(dy) <= trig.height + 1.6f
            if (inRange && (useActive || distSq <= trig.radius * trig.radius)) {
                if (!trig.activated || useActive) {
                    trig.activated = true
                    trig.pulseTimer = 0.8f
                    showMessage("Triggered: ${trig.event}")
                }
            }
        }

        // 6. Pickups
        for (p in pickups) {
            if (!p.active) {
                p.respawnTimer -= dt
                if (p.respawnTimer <= 0f) p.active = true
                continue
            }
            val dx = player.posX - p.x
            val dy = (player.posY - 0.5f) - p.y
            val dz = player.posZ - p.z
            if (dx * dx + dy * dy + dz * dz <= 1.65f * 1.65f) {
                val collected = when (p.kind) {
                    PickupKind.HEALTH -> if (player.health < player.maxHealth) {
                        player.health = (player.health + 25).coerceAtMost(player.maxHealth)
                        showMessage("+25 Health")
                        true
                    } else false
                    PickupKind.ARMOR -> if (player.armor < player.maxArmor) {
                        player.armor = (player.armor + 25).coerceAtMost(player.maxArmor)
                        showMessage("+25 Armor")
                        true
                    } else false
                    PickupKind.AMMO -> if (player.ammo < player.maxAmmo) {
                        player.ammo = (player.ammo + 24).coerceAtMost(player.maxAmmo)
                        showMessage("+24 Plasma")
                        true
                    } else false
                    PickupKind.WEAPON -> {
                        player.ammo = (player.ammo + 30).coerceAtMost(player.maxAmmo)
                        player.score += 50
                        showMessage("Weapon: ${p.name}")
                        true
                    }
                }
                if (collected) {
                    p.active = false
                    p.respawnTimer = 18f
                }
            }
        }

        // 7. Basic AI ticks
        stepEnemies(dt)

        // 8. Projectiles & sparks
        stepProjectiles(dt)
        stepSparks(dt)
    }

    private fun firePlayerWeapon() {
        if (player.ammo <= 0) {
            player.fireCooldown = 0.35f
            showMessage("Out of ammo — recharging")
            player.ammo = 15
            return
        }
        player.ammo--
        player.fireCooldown = FIRE_COOLDOWN_SEC
        player.muzzleFlash = 1f
        player.recoilKick = 1f

        val yawRad = Math.toRadians(player.yawDeg.toDouble()).toFloat()
        val pitchRad = Math.toRadians(player.pitchDeg.toDouble()).toFloat()
        val dirX = sin(yawRad) * cos(pitchRad)
        val dirY = sin(pitchRad)
        val dirZ = -cos(yawRad) * cos(pitchRad)

        val rightX = cos(yawRad)
        val rightZ = sin(yawRad)
        val spawnX = player.posX + rightX * 0.16f + dirX * 0.45f
        val spawnY = player.posY - 0.10f + dirY * 0.45f
        val spawnZ = player.posZ + rightZ * 0.16f + dirZ * 0.45f

        projectiles += SimProjectile(
            x = spawnX, y = spawnY, z = spawnZ,
            vx = dirX * PROJECTILE_SPEED,
            vy = dirY * PROJECTILE_SPEED,
            vz = dirZ * PROJECTILE_SPEED,
            fromPlayer = true,
            life = 2.4f,
            damage = 25
        )
        if (projectiles.size > MAX_PROJECTILES) {
            projectiles.removeAt(0)
        }
    }

    private fun stepEnemies(dt: Float) {
        for (e in enemies) {
            if (!e.alive) continue
            e.hitFlash = (e.hitFlash - dt * 5f).coerceAtLeast(0f)
            e.fireCooldown = (e.fireCooldown - dt).coerceAtLeast(0f)
            e.patrolPhase += dt

            val dx = player.posX - e.x
            val dy = (player.posY - 0.25f) - (e.y + e.height * 0.3f)
            val dz = player.posZ - e.z
            val distSq = dx * dx + dz * dz
            val dist = sqrt(distSq)

            if (dist < 28f && dist > 0.01f) {
                e.yawDeg = Math.toDegrees(atan2(dx.toDouble(), (-dz).toDouble())).toFloat()
                val hasLos = !hasWorldGeometry || raycastWorld(
                    e.x, e.y + e.height * 0.3f, e.z,
                    dx / dist, dy / max(dist, 0.1f), dz / dist,
                    dist
                ) == null

                if (hasLos && dist > 4.5f) {
                    val step = e.speed * dt
                    e.x += (dx / dist) * step
                    e.z += (dz / dist) * step
                }
                if (hasLos && e.fireCooldown <= 0f) {
                    e.fireCooldown = 1.9f
                    val fullDist = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.1f)
                    projectiles += SimProjectile(
                        x = e.x + (dx / fullDist) * (e.radius + 0.25f),
                        y = e.y + e.height * 0.3f,
                        z = e.z + (dz / fullDist) * (e.radius + 0.25f),
                        vx = (dx / fullDist) * (PROJECTILE_SPEED * 0.55f),
                        vy = (dy / fullDist) * (PROJECTILE_SPEED * 0.55f),
                        vz = (dz / fullDist) * (PROJECTILE_SPEED * 0.55f),
                        fromPlayer = false,
                        life = 2.6f,
                        damage = 10
                    )
                }
            } else {
                // Idle patrol sway around placed actor origin
                e.x = e.originX + sin(e.patrolPhase * 0.7f) * 1.4f
                e.z = e.originZ + cos(e.patrolPhase * 0.5f) * 1.4f
            }
        }
    }

    private fun stepProjectiles(dt: Float) {
        var idx = projectiles.size - 1
        while (idx >= 0) {
            val p = projectiles[idx]
            p.life -= dt
            if (p.life <= 0f) {
                projectiles.removeAt(idx)
                idx--
                continue
            }
            val stepX = p.vx * dt
            val stepY = p.vy * dt
            val stepZ = p.vz * dt
            val stepLen = sqrt(stepX * stepX + stepY * stepY + stepZ * stepZ)

            var remove = false
            // Check BSP wall/floor hit
            if (hasWorldGeometry && stepLen > 1e-4f) {
                val hit = raycastWorld(
                    p.x, p.y, p.z,
                    stepX / stepLen, stepY / stepLen, stepZ / stepLen,
                    stepLen
                )
                if (hit != null) {
                    val hx = p.x + (stepX / stepLen) * hit
                    val hy = p.y + (stepY / stepLen) * hit
                    val hz = p.z + (stepZ / stepLen) * hit
                    spawnSpark(hx, hy, hz, isEnemyHit = false)
                    remove = true
                }
            }

            if (!remove) {
                p.x += stepX
                p.y += stepY
                p.z += stepZ

                if (p.fromPlayer) {
                    for (e in enemies) {
                        if (!e.alive) continue
                        val ex = p.x - e.x
                        val ey = p.y - (e.y + e.height * 0.15f)
                        val ez = p.z - e.z
                        val r = e.radius + 0.25f
                        if (ex * ex + ez * ez <= r * r && kotlin.math.abs(ey) <= e.height * 0.65f) {
                            e.health -= p.damage
                            e.hitFlash = 1f
                            spawnSpark(p.x, p.y, p.z, isEnemyHit = true)
                            if (e.health <= 0) {
                                e.alive = false
                                player.score += 100
                                showMessage("Eliminated ${e.name} (+100)")
                            }
                            remove = true
                            break
                        }
                    }
                } else {
                    val px = p.x - player.posX
                    val py = p.y - (player.posY - 0.35f)
                    val pz = p.z - player.posZ
                    val r = player.radius + 0.22f
                    if (px * px + pz * pz <= r * r && kotlin.math.abs(py) <= 0.9f) {
                        applyPlayerDamage(p.damage)
                        remove = true
                    }
                }
            }

            if (remove) {
                projectiles.removeAt(idx)
            }
            idx--
        }
    }

    private fun applyPlayerDamage(amount: Int) {
        var remaining = amount
        if (player.armor > 0) {
            val absorbed = min(player.armor, remaining / 2 + 1)
            player.armor -= absorbed
            remaining -= absorbed
        }
        player.health = (player.health - remaining).coerceAtLeast(0)
        player.damageFlash = 1f
        if (player.health <= 0) {
            showMessage("Pawn downed — respawning")
            resetSimulation()
        }
    }

    private fun spawnSpark(x: Float, y: Float, z: Float, isEnemyHit: Boolean) {
        sparks += SimSpark(x, y, z, life = 0.28f, maxLife = 0.28f, isEnemyHit = isEnemyHit)
        if (sparks.size > 48) sparks.removeAt(0)
    }

    private fun stepSparks(dt: Float) {
        var i = sparks.size - 1
        while (i >= 0) {
            val s = sparks[i]
            s.life -= dt
            if (s.life <= 0f) sparks.removeAt(i)
            i--
        }
    }

    private fun resolvePlayerWorldCollision() {
        player.grounded = false
        val footY = player.posY - player.footHeight
        val radius = player.radius
        val minY = boundsMin.y - 0.1f

        if (!hasWorldGeometry) {
            // Reference grid floor plane at y = 0 when no BSP map is loaded
            if (footY <= 0f) {
                player.posY = player.footHeight
                if (player.velY < 0f) player.velY = 0f
                player.grounded = true
            }
            return
        }

        // Capsule approximation: check sphere at feet and chest against BSP triangles
        val centerY = player.posY - 0.55f
        for (tri in collisionTris) {
            if (player.posX + radius < tri.minX || player.posX - radius > tri.maxX) continue
            if (player.posZ + radius < tri.minZ || player.posZ - radius > tri.maxZ) continue
            if (player.posY + 0.25f < tri.minY || footY > tri.maxY) continue

            val checkY = if (tri.ny >= 0.5f || tri.ny <= -0.5f) footY + radius else centerY
            val closest = closestPointOnTri(player.posX, checkY, player.posZ, tri)
            val dx = player.posX - closest[0]
            val dy = checkY - closest[1]
            val dz = player.posZ - closest[2]
            val distSq = dx * dx + dy * dy + dz * dz
            if (distSq >= radius * radius || distSq < 1e-8f) continue

            val dist = sqrt(distSq)
            val pen = radius - dist
            val pushX = dx / dist
            val pushY = dy / dist
            val pushZ = dz / dist

            player.posX += pushX * pen
            player.posY += pushY * pen
            player.posZ += pushZ * pen

            if (pushY >= 0.55f) {
                player.grounded = true
                if (player.velY < 0f) player.velY = 0f
            } else {
                val vn = player.velX * pushX + player.velY * pushY + player.velZ * pushZ
                if (vn < 0f) {
                    player.velX -= pushX * vn
                    player.velY -= pushY * vn
                    player.velZ -= pushZ * vn
                }
            }
        }

        // Safety floor clamp so an unclosed BSP shell never falls infinitely
        if (player.posY < minY - 4f) {
            player.posX = boundsCenter.x
            player.posY = boundsMax.y.coerceAtMost(boundsMin.y + 4f)
            player.posZ = boundsCenter.z
            player.velX = 0f
            player.velY = 0f
            player.velZ = 0f
            showMessage("Recovered from out-of-bounds")
        }
    }

    private fun closestPointOnTri(px: Float, py: Float, pz: Float, t: CollisionTri): FloatArray {
        val abx = t.bx - t.ax; val aby = t.by - t.ay; val abz = t.bz - t.az
        val acx = t.cx - t.ax; val acy = t.cy - t.ay; val acz = t.cz - t.az
        val apx = px - t.ax; val apy = py - t.ay; val apz = pz - t.az

        val d1 = abx * apx + aby * apy + abz * apz
        val d2 = acx * apx + acy * apy + acz * apz
        if (d1 <= 0f && d2 <= 0f) return floatArrayOf(t.ax, t.ay, t.az)

        val bpx = px - t.bx; val bpy = py - t.by; val bpz = pz - t.bz
        val d3 = abx * bpx + aby * bpy + abz * bpz
        val d4 = acx * bpx + acy * bpy + acz * bpz
        if (d3 >= 0f && d4 <= d3) return floatArrayOf(t.bx, t.by, t.bz)

        val vc = d1 * d4 - d3 * d2
        if (vc <= 0f && d1 >= 0f && d3 <= 0f) {
            val v = d1 / (d1 - d3)
            return floatArrayOf(t.ax + v * abx, t.ay + v * aby, t.az + v * abz)
        }

        val cpx = px - t.cx; val cpy = py - t.cy; val cpz = pz - t.cz
        val d5 = abx * cpx + aby * cpy + abz * cpz
        val d6 = acx * cpx + acy * cpy + acz * cpz
        if (d6 >= 0f && d5 <= d6) return floatArrayOf(t.cx, t.cy, t.cz)

        val vb = d5 * d2 - d1 * d6
        if (vb <= 0f && d2 >= 0f && d6 <= 0f) {
            val w = d2 / (d2 - d6)
            return floatArrayOf(t.ax + w * acx, t.ay + w * acy, t.az + w * acz)
        }

        val va = d3 * d6 - d5 * d4
        if (va <= 0f && (d4 - d3) >= 0f && (d5 - d6) >= 0f) {
            val w = (d4 - d3) / ((d4 - d3) + (d5 - d6))
            return floatArrayOf(
                t.bx + w * (t.cx - t.bx),
                t.by + w * (t.cy - t.by),
                t.bz + w * (t.cz - t.bz)
            )
        }

        val denom = 1f / (va + vb + vc)
        val v = vb * denom
        val w = vc * denom
        return floatArrayOf(
            t.ax + abx * v + acx * w,
            t.ay + aby * v + acy * w,
            t.az + abz * v + acz * w
        )
    }

    /** Möller–Trumbore ray-triangle intersection against loaded BSP geometry. */
    fun raycastWorld(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        maxDist: Float
    ): Float? {
        var best = maxDist
        var hit = false
        for (t in collisionTris) {
            val e1x = t.bx - t.ax; val e1y = t.by - t.ay; val e1z = t.bz - t.az
            val e2x = t.cx - t.ax; val e2y = t.cy - t.ay; val e2z = t.cz - t.az
            val hx = dy * e2z - dz * e2y
            val hy = dz * e2x - dx * e2z
            val hz = dx * e2y - dy * e2x
            val a = e1x * hx + e1y * hy + e1z * hz
            if (a > -1e-6f && a < 1e-6f) continue
            val f = 1f / a
            val sx = ox - t.ax; val sy = oy - t.ay; val sz = oz - t.az
            val u = f * (sx * hx + sy * hy + sz * hz)
            if (u < 0f || u > 1f) continue
            val qx = sy * e1z - sz * e1y
            val qy = sz * e1x - sx * e1z
            val qz = sx * e1y - sy * e1x
            val v = f * (dx * qx + dy * qy + dz * qz)
            if (v < 0f || u + v > 1f) continue
            val dist = f * (e2x * qx + e2y * qy + e2z * qz)
            if (dist > 1e-4f && dist < best) {
                best = dist
                hit = true
            }
        }
        return if (hit) best else null
    }

    fun hudSnapshot(mode: ControlMode): SimHudSnapshot = SimHudSnapshot(
        controlMode = mode,
        health = player.health,
        maxHealth = player.maxHealth,
        armor = player.armor,
        maxArmor = player.maxArmor,
        ammo = player.ammo,
        maxAmmo = player.maxAmmo,
        score = player.score,
        aliveEnemies = enemies.count { it.alive },
        totalEnemies = enemies.size,
        triggersActivated = triggers.count { it.activated },
        totalTriggers = triggers.size,
        grounded = player.grounded,
        muzzleFlash = player.muzzleFlash,
        damageFlash = player.damageFlash,
        recoilKick = player.recoilKick,
        activeMessage = activeMessage,
        mapTitle = levelInfo.title,
        gameClass = gameInfo.gameClass,
        fixedTicks = fixedTickCount
    )

    /**
     * Generates GL_LINES vertices (7 floats: x,y,z,r,g,b,a) for dynamic projectiles,
     * enemy capsules, trigger volumes, pickups, PlayerStart markers, and impact sparks.
     */
    fun buildOverlayLines(): FloatArray {
        val out = ArrayList<Float>(512)
        fun line(
            x0: Float, y0: Float, z0: Float,
            x1: Float, y1: Float, z1: Float,
            r: Float, g: Float, b: Float, a: Float
        ) {
            out += x0; out += y0; out += z0; out += r; out += g; out += b; out += a
            out += x1; out += y1; out += z1; out += r; out += g; out += b; out += a
        }

        fun box(cx: Float, cy: Float, cz: Float, hx: Float, hy: Float, hz: Float, r: Float, g: Float, b: Float, a: Float) {
            val y0 = cy - hy; val y1 = cy + hy
            line(cx - hx, y0, cz - hz, cx + hx, y0, cz - hz, r, g, b, a)
            line(cx + hx, y0, cz - hz, cx + hx, y0, cz + hz, r, g, b, a)
            line(cx + hx, y0, cz + hz, cx - hx, y0, cz + hz, r, g, b, a)
            line(cx - hx, y0, cz + hz, cx - hx, y0, cz - hz, r, g, b, a)
            line(cx - hx, y1, cz - hz, cx + hx, y1, cz - hz, r, g, b, a)
            line(cx + hx, y1, cz - hz, cx + hx, y1, cz + hz, r, g, b, a)
            line(cx + hx, y1, cz + hz, cx - hx, y1, cz + hz, r, g, b, a)
            line(cx - hx, y1, cz + hz, cx - hx, y1, cz - hz, r, g, b, a)
            line(cx - hx, y0, cz - hz, cx - hx, y1, cz - hz, r, g, b, a)
            line(cx + hx, y0, cz - hz, cx + hx, y1, cz - hz, r, g, b, a)
            line(cx + hx, y0, cz + hz, cx + hx, y1, cz + hz, r, g, b, a)
            line(cx - hx, y0, cz + hz, cx - hx, y1, cz + hz, r, g, b, a)
        }

        // PlayerStart markers (subtle teal cross)
        for (s in spawnMarkers) {
            box(s.x, s.y + 0.5f, s.z, 0.35f, 0.5f, 0.35f, 0.1f, 0.9f, 0.85f, 0.55f)
        }

        // Enemy pawns
        for (e in enemies) {
            if (!e.alive) continue
            val r = if (e.hitFlash > 0.1f) 1f else 0.98f
            val g = if (e.hitFlash > 0.1f) 0.95f else 0.28f
            val b = if (e.hitFlash > 0.1f) 0.95f else 0.24f
            box(e.x, e.y, e.z, e.radius, e.height * 0.5f, e.radius, r, g, b, 0.92f)
            // Health tick above enemy
            val hpFrac = (e.health.toFloat() / e.maxHealth.toFloat()).coerceIn(0f, 1f)
            val barY = e.y + e.height * 0.5f + 0.22f
            val halfW = e.radius * 1.1f
            line(e.x - halfW, barY, e.z, e.x - halfW + (halfW * 2f * hpFrac), barY, e.z, 0.2f, 1f, 0.45f, 0.95f)
        }

        // Triggers (emerald diamonds)
        for (t in triggers) {
            val g = if (t.activated) 1f else 0.78f
            val a = if (t.pulseTimer > 0f) 1f else 0.52f
            val r = if (t.pulseTimer > 0f) 0.9f else 0.15f
            val rr = min(t.radius, 1.4f)
            line(t.x, t.y + rr, t.z, t.x + rr, t.y, t.z, r, g, 0.55f, a)
            line(t.x, t.y + rr, t.z, t.x - rr, t.y, t.z, r, g, 0.55f, a)
            line(t.x, t.y + rr, t.z, t.x, t.y, t.z + rr, r, g, 0.55f, a)
            line(t.x, t.y + rr, t.z, t.x, t.y, t.z - rr, r, g, 0.55f, a)
            line(t.x, t.y - rr, t.z, t.x + rr, t.y, t.z, r, g, 0.55f, a)
            line(t.x, t.y - rr, t.z, t.x - rr, t.y, t.z, r, g, 0.55f, a)
            line(t.x, t.y - rr, t.z, t.x, t.y, t.z + rr, r, g, 0.55f, a)
            line(t.x, t.y - rr, t.z, t.x, t.y, t.z - rr, r, g, 0.55f, a)
        }

        // Pickups (rotating gold octahedra)
        val spin = elapsedTime * 2.2f
        val sc = cos(spin) * 0.35f
        val ss = sin(spin) * 0.35f
        for (p in pickups) {
            if (!p.active) continue
            val bob = sin(elapsedTime * 3.1f + p.id) * 0.10f
            val py = p.y + bob
            val (pr, pg, pb) = when (p.kind) {
                PickupKind.HEALTH -> Triple(0.25f, 0.95f, 0.45f)
                PickupKind.ARMOR -> Triple(0.25f, 0.72f, 1.0f)
                PickupKind.AMMO -> Triple(1.0f, 0.85f, 0.2f)
                PickupKind.WEAPON -> Triple(1.0f, 0.62f, 0.18f)
            }
            line(p.x, py + 0.38f, p.z, p.x + sc, py, p.z + ss, pr, pg, pb, 0.9f)
            line(p.x, py + 0.38f, p.z, p.x - sc, py, p.z - ss, pr, pg, pb, 0.9f)
            line(p.x, py - 0.38f, p.z, p.x + sc, py, p.z + ss, pr, pg, pb, 0.9f)
            line(p.x, py - 0.38f, p.z, p.x - sc, py, p.z - ss, pr, pg, pb, 0.9f)
        }

        // Projectiles (bright plasma tracer streaks)
        for (proj in projectiles) {
            val len = sqrt(proj.vx * proj.vx + proj.vy * proj.vy + proj.vz * proj.vz).coerceAtLeast(0.1f)
            val tail = 0.65f
            val tx = proj.x - (proj.vx / len) * tail
            val ty = proj.y - (proj.vy / len) * tail
            val tz = proj.z - (proj.vz / len) * tail
            if (proj.fromPlayer) {
                line(tx, ty, tz, proj.x, proj.y, proj.z, 0.15f, 0.98f, 1.0f, 1.0f)
            } else {
                line(tx, ty, tz, proj.x, proj.y, proj.z, 1.0f, 0.48f, 0.12f, 1.0f)
            }
        }

        // Impact sparks
        for (s in sparks) {
            val frac = (s.life / s.maxLife).coerceIn(0f, 1f)
            val r = 0.15f + (1f - frac) * 0.45f
            val cr = if (s.isEnemyHit) 1f else 0.35f
            val cg = if (s.isEnemyHit) 0.35f else 0.98f
            val cb = if (s.isEnemyHit) 0.2f else 1f
            line(s.x - r, s.y, s.z, s.x + r, s.y, s.z, cr, cg, cb, frac)
            line(s.x, s.y - r, s.z, s.x, s.y + r, s.z, cr, cg, cb, frac)
            line(s.x, s.y, s.z - r, s.x, s.y, s.z + r, cr, cg, cb, frac)
        }

        return FloatArray(out.size) { out[it] }
    }

    companion object {
        const val FIXED_DT = 1f / 60f
        private const val MAX_FRAME_DT = 0.05f
        private const val MAX_SUBSTEPS = 4
        private const val MAX_COLLISION_TRIS = 24000
        private const val MAX_PROJECTILES = 96
        private const val BASE_WALK_SPEED = 7.2f
        private const val JUMP_VELOCITY = 6.8f
        private const val FIRE_COOLDOWN_SEC = 0.16f
        private const val PROJECTILE_SPEED = 36f
    }
}
