package com.example.gongbaiwan.game

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.gongbaiwan.audio.GameAudio
import com.example.gongbaiwan.interaction.ControllerTracker
import com.example.gongbaiwan.interaction.HandTracker
import com.example.gongbaiwan.interaction.HandTracker.Companion.distanceTo
import com.example.gongbaiwan.interaction.HeadTracker
import com.example.gongbaiwan.scene.ChristmasWorld
import com.example.gongbaiwan.tiger.WhiteTiger
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.SphereOption
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.sqrt

/**
 * 把场景、老虎、手势交互串起来的体验层。
 *
 * 交互规则：
 * - 手伸到虎头 / 虎背两侧 / 屁股附近 → 抚摸，老虎按部位做出不同反应（头动、拱背、摇尾巴）
 * - 捏合（或手柄扳机）抓起托盘上的肉 → 抬手一抛，肉带着初速度飞出去落地
 * - 老虎会低头把落在面前的肉叼起来吃掉
 * - 把肉直接送到嘴边松手 → 老虎原地开吃
 * - 指向光点捏合 / 按扳机 → 传送到那个位置
 */
class TigerExperience {

    val world = ChristmasWorld()
    val tiger = WhiteTiger()
    val hands = HandTracker()
    val pads = ControllerTracker()
    val head = HeadTracker()
    private var audio: GameAudio? = null

    // ---------- HUD 状态 ----------
    var tigerStateText by mutableStateOf("待机")
        private set
    var petCount by mutableIntStateOf(0)
        private set
    var feedCount by mutableIntStateOf(0)
        private set
    var handStatusText by mutableStateOf("正在连接手部追踪…")
        private set
    var tipText by mutableStateOf("把手伸到宫百万脑袋附近，轻轻摸它一把")
        private set
    var holdingFood by mutableStateOf(false)
        private set
    var errorText by mutableStateOf<String?>(null)
        private set

    private var content: SpatialViewContent? = null
    private var ready = false

    private val foodEntities = mutableListOf<FoodItem>()
    private val props = mutableListOf<Entity>()
    private val meshes = mutableListOf<MeshResource>()
    private val materials = mutableListOf<Material>()

    private lateinit var meatMesh: MeshResource
    private lateinit var meatMat: Material
    private lateinit var plateMat: Material
    private lateinit var plateGridMat: UnlitMaterial
    private lateinit var boxMesh: MeshResource

    private var meatTemplate: Entity? = null
    private var grabbed: FoodItem? = null

    /** 当前正在被老虎吃的唯一一块肉：进食动画只允许操作它 */
    private var eatingFood: FoodItem? = null

    /** 老虎还在嚼上一块时，排队等着被吃的肉（一次只消耗一块） */
    private val foodQueue = mutableListOf<FoodItem>()

    /** 老虎吃完一口后，下一帧再处理队列（回调发生在状态切回 IDLE 之前） */
    private var pendingQueueServe = false
    private var petCooldown = 0f
    private var chuffCooldown = 0f

    /** 当前循环抚摸音对应的区域；与候选区域配合做迟滞切换 */
    private var loopPetZone: WhiteTiger.PetZone? = null
    private var pendingLoopPetZone: WhiteTiger.PetZone? = null
    private var pendingLoopZoneSinceMs = 0L
    private var lastHandSeen = 0f
    private var anchoredToPlayer = false
    private var handLogTimer = 0f

    /** 连续戳老虎的次数（戳急了会生气）与搞笑动作轮换指针 */
    private var touchStreak = 0
    private var trickIndex = 0
    private var lastTouchMs = 0L

    /** 手部速度估计（抛肉用） */
    private var lastHandPos: Vector3? = null
    private var handVelocity = Vector3(0f, 0f, 0f)

    private class FoodItem(
        val entity: Entity,
        val home: Vector3,
        var held: Boolean = false,
        var eaten: Boolean = false,
        var flying: Boolean = false,
        /** 已被锁定为「当前这一口」，进食动画只搬运这一块，其他肉不会被连带吃掉 */
        var eating: Boolean = false,
        /** 这块肉是不是被手柄激光抓起来的（持有期跟随手柄，而不是手势捏合点） */
        var heldByController: Boolean = false,
        var velocity: Vector3 = Vector3(0f, 0f, 0f),
        /** 落地点，被叼起来时从这里抬到嘴边 */
        var landing: Vector3? = null,
        /** 持在手里时的平滑跟随点，避免肉在手指间抖动 */
        var hold: Vector3? = null,
    )

    /** 手柄射线当前悬停 / 命中的肉（用于放大高亮） */
    private var hoveredFood: FoodItem? = null

    /** 手势 / 扳机的迟滞按住状态：按下和松开用不同阈值，防止数值抖动让肉突然脱手 */
    private var gestureGripHeld = false
    private var controllerGripHeld = false

    /** 本帧手柄射线命中的肉与命中点（指针光点、抓取共用同一份结果） */
    private var controllerAimHit: FoodItem? = null
    private var controllerAimPoint: Vector3? = null

    /** 手柄射线指针端点的小光球 */
    private var pointerDot: Entity? = null

    /** 射线检测结果 */
    private class RayHit(val item: FoodItem, val point: Vector3, val distance: Float)

    suspend fun attach(viewContent: SpatialViewContent) {
        content = viewContent
        hands.start()
        pads.start()
        head.start()
        audio = GameAudio(com.example.gongbaiwan.platform.AppContextHolder.context).also {
            it.startBgm()
        }
        world.attach(viewContent)
        world.build()
        tiger.placeAt(ChristmasWorld.TIGER_POS)
        tiger.build(viewContent) { entity -> world.addProp(entity) }
        // 老虎吃完肉后把地上的肉收掉
        tiger.onFoodEaten = { onTigerFinishedEating() }
        buildFeedTable(viewContent)
        handStatusText = "等待手部进入视野"
        Log.i(
            TAG,
            "scene ready, tiger at ${tiger.position} (arena center), triangles=${tiger.triangleCount}"
        )
        ready = true
    }

    private fun createFoodResources() {
        // 直角盒 12 面；圆角盒会被细分成 8972 面，投喂道具用不起
        boxMesh = MeshResource.createBox(Vector3(1f, 1f, 1f), 0f).also { it.toGlobal(); meshes.add(it) }
        meatMesh = MeshResource.createSphere(
            SphereOption(1f).setTopology(com.pico.spatial.core.ecs.resource.PrimitiveSphereTopology.ICOSAHEDRON)
        ).also { it.toGlobal(); meshes.add(it) }

        meatMat = pbr(0.72f, 0.22f, 0.2f, 0.55f)
        plateMat = pbr(0.55f, 0.33f, 0.18f, 0.7f)
        plateGridMat = unlit(0.92f, 0.9f, 0.86f)
    }

    private fun pbr(r: Float, g: Float, b: Float, roughness: Float): Material {
        val material = PhysicallyBasedMaterial.create(BlendingMode.OPAQUE)
        material.setBaseColor(Color4(r, g, b, 1f))
        material.setRoughness(roughness)
        material.toGlobal()
        materials.add(material)
        return material
    }

    private fun unlit(r: Float, g: Float, b: Float): UnlitMaterial {
        val material = UnlitMaterial.create(BlendingMode.OPAQUE)
        material.setBaseColor(Color4(r, g, b, 1f))
        material.toGlobal()
        materials.add(material)
        return material
    }

    /** 玩家右手边的投喂台：一块木托盘 + 三块肉 */
    private suspend fun buildFeedTable(viewContent: SpatialViewContent) {
        createFoodResources()
        meatTemplate = runCatching { Entity.loadSuspend("asset://models/meat.glb") }.getOrNull()

        // 托盘放在玩家右手前方一臂距离，站着就能捏到
        val tablePos = Vector3(0.48f, 0.9f, -0.62f)
        addMesh(boxMesh, plateMat, tablePos, Vector3(0.62f, 0.05f, 0.42f))
        repeat(3) { index ->
            addMesh(
                boxMesh, plateGridMat,
                Vector3(tablePos.x, tablePos.y + 0.03f, tablePos.z - 0.13f + index * 0.13f),
                Vector3(0.56f, 0.008f, 0.012f),
            )
        }
        addMesh(boxMesh, plateMat, Vector3(tablePos.x, 0.44f, tablePos.z), Vector3(0.1f, 0.84f, 0.1f))

        val homes = listOf(
            Vector3(tablePos.x - 0.16f, tablePos.y + 0.09f, tablePos.z + 0.08f),
            Vector3(tablePos.x + 0.02f, tablePos.y + 0.09f, tablePos.z - 0.09f),
            Vector3(tablePos.x + 0.18f, tablePos.y + 0.09f, tablePos.z + 0.06f),
        )
        homes.forEach { home ->
            val meat = Entity()
            meat.components.set(TransformComponent().apply { position = home })

            val clone = meatTemplate?.clone()
            if (clone != null) {
                clone.components[TransformComponent::class.java]?.apply {
                    setScaleVector(Vector3(MEAT_SCALE, MEAT_SCALE, MEAT_SCALE))
                }
                meat.addChild(clone)
            } else {
                // 兜底：球体拼肉团
                val chunkA = Entity()
                chunkA.components.set(TransformComponent().apply {
                    scaleVector = Vector3(0.085f, 0.062f, 0.105f)
                })
                chunkA.components.set(ModelComponent(meatMesh, meatMat))
                meat.addChild(chunkA)

                val chunkB = Entity()
                chunkB.components.set(TransformComponent().apply {
                    position = Vector3(0.045f, 0.022f, -0.03f)
                    scaleVector = Vector3(0.055f, 0.045f, 0.065f)
                })
                chunkB.components.set(ModelComponent(meatMesh, meatMat))
                meat.addChild(chunkB)
            }

            world.addProp(meat)
            foodEntities.add(FoodItem(meat, home))
            props.add(meat)
        }

        // 手柄激光指针端点：一个黄色小光球，让玩家清楚射线落到了哪里、有没有指到肉排
        val dot = Entity()
        val pointerMaterial = unlit(1f, 0.82f, 0.25f)
        dot.components.set(TransformComponent().apply {
            scaleVector = Vector3(POINTER_SCALE, POINTER_SCALE, POINTER_SCALE)
        })
        dot.components.set(ModelComponent(meatMesh, pointerMaterial))
        dot.enabled = false
        world.addProp(dot)
        props.add(dot)
        pointerDot = dot
    }

    private fun addMesh(
        mesh: MeshResource,
        material: Material,
        position: Vector3,
        scale: Vector3,
    ): Entity {
        val entity = Entity()
        entity.components.set(TransformComponent().apply {
            this.position = position
            scaleVector = scale
        })
        entity.components.set(ModelComponent(mesh, material))
        world.addProp(entity)
        props.add(entity)
        return entity
    }

    // ---------------- 每帧 ----------------

    fun update(dt: Float) {
        if (!ready) return
        // 拿到头显位姿后，把整个场景摆到玩家脚下、正对玩家朝向
        if (!anchoredToPlayer) {
            val headPos = head.position
            if (headPos != null && world.anchorToPlayer(headPos, head.yaw)) {
                anchoredToPlayer = true
                tipText = "场景已摆到你脚下，前面就是宫百万"
                // 核对「老虎」和「木台」是不是同一块区域，方便排查站位
                val tigerWorld = world.toWorld(tiger.position)
                val arenaWorld = world.toWorld(
                    Vector3(ChristmasWorld.ARENA_CENTER_X, ChristmasWorld.ARENA_TOP, ChristmasWorld.ARENA_CENTER_Z)
                )
                Log.i(
                    TAG,
                    "placement check: tigerWorld=$tigerWorld arenaCenter=$arenaWorld " +
                        "arenaRadius=${ChristmasWorld.ARENA_RADIUS} playerFloor=$headPos",
                )
            }
        }
        world.update(dt)
        tiger.update(dt)
        handleSticks(dt)
        // 2.5 秒没再碰它就忘掉「被戳急了」这件事
        if (System.currentTimeMillis() - lastTouchMs > 2500L) touchStreak = 0
        petCooldown = (petCooldown - dt).coerceAtLeast(0f)
        chuffCooldown = (chuffCooldown - dt).coerceAtLeast(0f)

        trackHandVelocity(dt)
        updateHandStatus()
        handlePetting()
        handleFood()
        updateControllerPointer()
        updateFoodPhysics(dt)
        // 老虎吃完一口后的回调发生在状态切回 IDLE 之前，队列在下一帧在这里接续
        if (pendingQueueServe) {
            pendingQueueServe = false
            serveNextQueuedFood()
        }
        updateHudText()
        updateInteractionAudio(dt)
        logHandCheck(dt)
    }

    /** 视野高度：按钮「升高」对应视点抬高；场景整体上移在 VR 里等价于视点降低，所以反向传值 */
    fun adjustViewHeight(delta: Float) {
        world.adjustViewHeight(-delta)
        tipText = if (delta > 0f) "视野抬高了一点" else "视野降低了一点"
    }

    /** 左右微调朝向（弧度）：把老虎挪到视线正中间 */
    fun nudgeYaw(delta: Float) {
        world.turnPlayer(delta)
        tipText = if (delta > 0f) "视角向右微调" else "视角向左微调"
    }

    /** 直接把老虎在它的圆形地盘上左右挪（不影响玩家视角） */
    fun moveTigerSideways(delta: Float) {
        tiger.moveBy(delta * 2f, 0f)
        Log.i(TAG, "tiger moved by button: now at ${tiger.position}")
        tipText = if (delta < 0f) "宫百万往左挪了一点" else "宫百万往右挪了一点"
    }

    /** 把老虎往远处 / 近处挪 */
    fun moveTigerDepth(delta: Float) {
        tiger.moveBy(0f, delta * 2f)
        Log.i(TAG, "tiger moved by button: now at ${tiger.position}")
        tipText = if (delta < 0f) "宫百万往后退了一点" else "宫百万往前挪了一点"
    }

    /** 面对现在看的方向重新对齐：把老虎摆到正前方 */
    fun realignInFront() {
        val headPos = head.position ?: return
        world.recenterToPlayer(headPos, head.yaw)
        tipText = "已经把宫百万摆到你正前方"
    }

    /**
     * HUD「老虎位置重置」：互动后老虎脑袋别不回来、肉喂不出去时一键恢复。
     * 老虎回到圆盘中心并面朝投喂台；正在吃 / 排队的肉放回托盘，
     * 玩家手里正握着的那块保留，不打断抓握。
     */
    fun resetTigerPosition() {
        pendingQueueServe = false
        eatingFood?.let { restoreFood(it) }
        eatingFood = null
        foodQueue.toList().forEach { restoreFood(it) }
        foodQueue.clear()
        hoveredFood = null
        controllerAimHit = null
        controllerAimPoint = null
        tiger.resetTo(ChristmasWorld.TIGER_POS)
        Log.i(TAG, "tiger reset by HUD button: ${tiger.position} heading=${tiger.currentHeading()}")
        tipText = "宫百万已回到圆盘中心、重新面朝投喂台，可以继续投喂"
    }

    /** HUD「肉排重置」：三块肉都被吃掉 / 弄丢后，把三块肉排全部恢复到托盘原位 */
    fun resetFood() {
        grabbed = null
        holdingFood = false
        eatingFood = null
        foodQueue.clear()
        pendingQueueServe = false
        hoveredFood = null
        controllerAimHit = null
        controllerAimPoint = null
        foodEntities.forEach { item ->
            item.eaten = false
            item.held = false
            item.heldByController = false
            item.eating = false
            item.flying = false
            item.velocity = Vector3(0f, 0f, 0f)
            item.landing = null
            item.hold = null
            item.entity.enabled = true
            item.entity.components[TransformComponent::class.java]?.apply {
                setPosition(item.home)
                scaleVector = Vector3(1f, 1f, 1f)
                eulerAngles = EulerAngles(0f, 0f, 0f)
            }
        }
        Log.i(TAG, "food reset by HUD button: ${foodEntities.size} steaks restored at tray")
        tipText = "三块肉排都已放回托盘，可以继续投喂"
    }

    /**
     * 手柄摇杆：左摇杆前后左右移动，右摇杆左右转向（左拨 = 向左转）。
     * 移动是「把整个场景往反方向挪」，人站在原地不动就相当于自己在走。
     */
    private fun handleSticks(dt: Float) {
        if (!pads.isStickFresh) return
        val dead = 0.18f
        val leftX = if (kotlin.math.abs(pads.leftStickX) > dead) pads.leftStickX else 0f
        val leftY = if (kotlin.math.abs(pads.leftStickY) > dead) pads.leftStickY else 0f
        val rightX = if (kotlin.math.abs(pads.rightStickX) > dead) pads.rightStickX else 0f

        if (leftX != 0f || leftY != 0f) {
            val speed = MOVE_SPEED * dt
            // 按「玩家当前朝向」换算：推前永远是往前走、推左永远是往左走，
            // 不管玩家把头/身子转到哪个方向都不会再反
            val yaw = head.yaw
            val fx = -kotlin.math.sin(yaw)
            val fz = -kotlin.math.cos(yaw)
            val rx = kotlin.math.cos(yaw)
            val rz = -kotlin.math.sin(yaw)
            val forward = leftY * speed
            val strafe = leftX * speed
            // movePlayer 挪的是场景，玩家位移取反
            world.movePlayer(
                -(fx * forward + rx * strafe),
                -(fz * forward + rz * strafe),
            )
        }
        if (rightX != 0f) {
            // 正角度 = 向右转，所以向右拨（正 x）就是正角度
            world.turnPlayer(rightX * TURN_SPEED * dt)
        }
    }

    /** 玩家走远（离虎头超过 2.4m 持续 2 秒）就把场景挪回他面前，避免「怎么都摸不到老虎」 */
    /** 估计手的移动速度，松手时用来决定「是放下还是抛出去」 */
    private fun trackHandVelocity(dt: Float) {
        val point = handLikePoint(tiger.bodyWorldPosition()) ?: return
        val previous = lastHandPos
        if (previous != null && dt > 0.0001f) {
            val vx = (point.x - previous.x) / dt
            val vy = (point.y - previous.y) / dt
            val vz = (point.z - previous.z) / dt
            // 平滑一下，避免单帧抖动被当成猛抛
            handVelocity = Vector3(
                handVelocity.x * 0.6f + vx * 0.4f,
                handVelocity.y * 0.6f + vy * 0.4f,
                handVelocity.z * 0.6f + vz * 0.4f,
            )
        }
        lastHandPos = point
    }

    /** 每两秒打一条手与虎头的距离，方便对着日志校准手势判定 */
    private fun logHandCheck(dt: Float) {
        if (!hands.isTracking && !pads.isTracking) return
        handLogTimer += dt
        if (handLogTimer < 2f) return
        handLogTimer = 0f
        val headWorld = world.toWorld(tiger.headWorldPosition())
        val point = handLikePoint(headWorld)
        Log.i(
            TAG,
            "input check: hand=$point head=$headWorld dist=${point?.distanceTo(headWorld)} " +
                "pinch=${maxOf(hands.leftPinch, hands.rightPinch)} trigger=${pads.rightTrigger} " +
                "tiger=${tiger.state} tigerStage=${tiger.position}",
        )
    }

    /** 用「掌心 → 指尖」当射线，找出正被指着的光点 */
    /** 抓肉用的握持点：手势取拇指—食指捏合中点，手柄优先取手柄本体（真正握在手里的位置） */
    private fun actionHandPoint(): Vector3? {
        if (hands.isFresh) {
            val right = hands.rightGripPoint
            val left = hands.leftGripPoint
            if (hands.rightPinch >= hands.leftPinch && right != null) return right
            if (left != null) return left
            if (right != null) return right
        }
        return pads.rightPos ?: pads.leftPos ?: pads.handPoint()
    }

    /** 手上的取点：优先用手，没检测到手就用手柄（手柄往前 8cm 当手心） */
    private fun handLikePoint(target: Vector3): Vector3? =
        hands.nearestHandPoint(target) ?: pads.handPoint()

    /** 点到线段的最短距离（判断手离虎身有多近） */
    private fun distanceToSegment(p: Vector3, a: Vector3, b: Vector3): Float {
        val abx = b.x - a.x
        val aby = b.y - a.y
        val abz = b.z - a.z
        val apx = p.x - a.x
        val apy = p.y - a.y
        val apz = p.z - a.z
        val len2 = abx * abx + aby * aby + abz * abz
        val t = if (len2 <= 0.0001f) 0f else ((apx * abx + apy * aby + apz * abz) / len2).coerceIn(0f, 1f)
        val dx = p.x - (a.x + abx * t)
        val dy = p.y - (a.y + aby * t)
        val dz = p.z - (a.z + abz * t)
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun updateHandStatus() {
        if (hands.isTracking) {
            lastHandSeen = 0f
            handStatusText = "手部追踪已就绪"
        } else {
            lastHandSeen += 0.016f
            handStatusText = if (lastHandSeen > 2f) {
                "没有检测到手：请把手抬到胸前，掌心朝内"
            } else {
                "正在追踪手…"
            }
        }
    }

    /**
     * 抚摸：按手离虎头 / 虎背 / 屁股哪个最近，触发不同的反应。
     * 摸头 → 只有脑袋偏过来蹭；摸背 → 拱背回头；摸屁股 → 尾巴甩起来。
     */
    private fun handlePetting() {
        val headWorld = world.toWorld(tiger.headWorldPosition())
        val rumpWorld = world.toWorld(tiger.rumpWorldPosition())
        val (spineA, spineB) = tiger.spineWorldPoints()
        val spineAWorld = world.toWorld(spineA)
        val spineBWorld = world.toWorld(spineB)

        // 手和手柄都算「触碰来源」：谁离老虎更近就用谁，
        // 这样开着双手追踪也照样能用手柄去碰老虎
        val candidates = mutableListOf<Vector3>()
        if (hands.isFresh) {
            hands.leftHandPoint?.let { candidates.add(it) }
            hands.rightHandPoint?.let { candidates.add(it) }
        }
        if (pads.isTracking) {
            pads.handPoint()?.let { candidates.add(it) }
        }
        if (candidates.isEmpty()) return

        var point = candidates[0]
        var zone = WhiteTiger.PetZone.HEAD
        var distance = Float.MAX_VALUE
        candidates.forEach { candidate ->
            val headDistance = candidate.distanceTo(headWorld)
            val rumpDistance = candidate.distanceTo(rumpWorld)
            val bodyDistance = distanceToSegment(candidate, spineAWorld, spineBWorld)
            val candidateZone = when {
                headDistance <= rumpDistance && headDistance <= bodyDistance -> WhiteTiger.PetZone.HEAD
                rumpDistance <= bodyDistance -> WhiteTiger.PetZone.RUMP
                else -> WhiteTiger.PetZone.BODY
            }
            val candidateDistance = when (candidateZone) {
                WhiteTiger.PetZone.HEAD -> headDistance
                WhiteTiger.PetZone.RUMP -> rumpDistance
                WhiteTiger.PetZone.BODY -> bodyDistance
            }
            if (candidateDistance < distance) {
                distance = candidateDistance
                point = candidate
                zone = candidateZone
            }
        }
        // 判定半径放宽：手臂伸直再加一点前倾也要能摸到
        val reach = if (zone == WhiteTiger.PetZone.HEAD) 0.55f else 0.65f
        if (distance > reach) return

        val side = if (point.x >= tiger.bodyWorldPosition().let { world.toWorld(it).x }) 1f else -1f
        val lookUp = ((point.y - headWorld.y) / 0.4f).coerceIn(-1f, 1f)

        // 连续戳同一个地方戳急了 → 生气；其余情况轮流放搞笑动作，剩下的才是普通蹭手
        touchStreak += 1
        if (petCooldown <= 0f) {
            petCount += 1
            petCooldown = 0.9f
            chuffCooldown = 1.2f
            when {
                touchStreak >= 5 -> {
                    touchStreak = 0
                    tiger.playTrick(WhiteTiger.Trick.ANGRY)
                    audio?.playGrowl()
                    tipText = "宫百万被戳烦了，压着嗓子低吼一声"
                }
                touchStreak % 2 == 0 -> {
                    val next = TRICKS[trickIndex % TRICKS.size]
                    trickIndex += 1
                    tiger.playTrick(next)
                    // 连续触摸时音效走节流入口：上一遍没播完 / 间隔不足就跳过，
                    // 动作照常播放，只是不堆音效
                    when (next) {
                        WhiteTiger.Trick.ANGRY -> audio?.playPetCue(3)
                        WhiteTiger.Trick.SHAKE -> audio?.playPetCue(4)
                        WhiteTiger.Trick.SNEEZE -> audio?.playPetCue(1)
                        WhiteTiger.Trick.HAPPY -> audio?.playPetCue(2)
                        WhiteTiger.Trick.NAP -> audio?.playPetCue(5)
                        else -> audio?.playPetCue(0)
                    }
                    tipText = trickTip(next)
                }
                else -> {
                    tiger.pet(zone, side, lookUp)
                    audio?.playRandomPetCue()
                    tipText = when (zone) {
                        WhiteTiger.PetZone.HEAD -> "宫百万眯起眼睛，把脑袋偏过来蹭你的手"
                        WhiteTiger.PetZone.BODY -> "宫百万拱起背，回头看你摸它的地方"
                        WhiteTiger.PetZone.RUMP -> "宫百万屁股一扭，尾巴甩得飞快"
                    }
                }
            }
        } else {
            tiger.pet(zone, side, lookUp)
        }
        lastTouchMs = System.currentTimeMillis()
    }

    private fun trickTip(trick: WhiteTiger.Trick): String = when (trick) {
        WhiteTiger.Trick.SPIN -> "宫百万原地转了一整圈，尾巴都甩飞了"
        WhiteTiger.Trick.ROLL -> "宫百万侧身打了个滚，撒了一地雪"
        WhiteTiger.Trick.HOP -> "宫百万蹦了两下，像个大猫崽"
        WhiteTiger.Trick.SHAKE -> "宫百万疯狂甩头，耳朵都在飞"
        WhiteTiger.Trick.STRETCH -> "宫百万伸了个大懒腰，屁股翘得老高"
        WhiteTiger.Trick.NAP -> "宫百万趴下眯了一会儿，尾巴尖还在动"
        WhiteTiger.Trick.SNEEZE -> "宫百万打了个喷嚏，胡子都在抖"
        WhiteTiger.Trick.ANGRY -> "宫百万生气了，压着嗓子低吼"
        WhiteTiger.Trick.HAPPY -> "宫百万蹭你，头上冒爱心"
        WhiteTiger.Trick.LOOK_BACK -> "宫百万扭头盯着你：你摸哪儿呢？"
    }

    /**
     * 抓肉 / 握在手里靠近投喂 / 松手抛出。
     * 两种抓取来源分开处理，避免手势数据抖动影响手柄抓握稳定性：
     * - 手柄：激光射线直接指到肉排，扣扳机抓取，肉稳定吸附在手柄前方；
     * - 手势：拇指—食指捏合中点贴近肉排时抓取，肉跟随捏合点。
     */
    private fun handleFood() {
        val mouthWorld = world.toWorld(tiger.mouthWorldPosition())
        val controllerRay = pads.ray()
        val aimHit = if (controllerRay != null) {
            raycastFood(controllerRay.first, controllerRay.second)
        } else {
            null
        }
        controllerAimHit = aimHit?.item
        controllerAimPoint = aimHit?.point

        // 迟滞判定：超过按下阈值才算抓住，低于松开阈值才算松手，中间区间保持原状态
        val gestureRaw = if (hands.isFresh) maxOf(hands.leftPinch, hands.rightPinch) else 0f
        if (!gestureGripHeld && gestureRaw > PINCH_ON_THRESHOLD) gestureGripHeld = true
        else if (gestureGripHeld && gestureRaw < PINCH_OFF_THRESHOLD) gestureGripHeld = false
        val triggerRaw = maxOf(pads.rightTrigger, pads.leftTrigger)
        if (!controllerGripHeld && triggerRaw > TRIGGER_ON_THRESHOLD) controllerGripHeld = true
        else if (controllerGripHeld && triggerRaw < TRIGGER_OFF_THRESHOLD) controllerGripHeld = false

        val gesturePinch = gestureGripHeld
        val controllerPinch = controllerGripHeld
        val handPoint = actionHandPoint()

        val current = grabbed
        if (current == null) {
            updateHover(aimHit?.item)
            // 1) 手柄激光精确选取：射线指到哪块肉就抓哪块，不用把手柄凑到托盘上。
            //    肉第一帧直接吸附到手柄握点，避免从远处命中点飞过来的延迟感。
            if (aimHit != null && controllerPinch) {
                grabFood(aimHit.item, heldByController = true, gripWorld = controllerGripPoint() ?: aimHit.point)
                return
            }
            // 2) 手势捏合：拇指—食指中点贴近肉排时抓起
            if (gesturePinch && handPoint != null) {
                val candidate = foodEntities
                    .filter { !it.eaten && !it.held && !it.eating }
                    .minByOrNull {
                        handPoint.distanceTo(
                            world.toWorld(it.entity.components[TransformComponent::class.java]?.position ?: it.home)
                        )
                    }
                    ?: return
                val meatWorld = world.toWorld(
                    candidate.entity.components[TransformComponent::class.java]?.position ?: candidate.home
                )
                if (handPoint.distanceTo(meatWorld) < GRAB_RADIUS) {
                    grabFood(candidate, heldByController = false, gripWorld = handPoint)
                }
            }
            return
        }

        // 已经抓住：去掉射线悬停高亮
        if (hoveredFood != null) updateHover(null)

        // 持有期间按抓取来源把肉稳定握在对应手上
        val useController = current.heldByController && pads.isTracking
        val gripWorld: Vector3? = if (useController) controllerGripPoint() else handPoint
        if (gripWorld != null) {
            val target = world.toStage(gripWorld)
            val follow = if (useController) HOLD_FOLLOW_PAD else HOLD_FOLLOW
            val previous = current.hold
            val smoothed = if (previous == null) {
                target
            } else {
                Vector3(
                    previous.x + (target.x - previous.x) * follow,
                    previous.y + (target.y - previous.y) * follow,
                    previous.z + (target.z - previous.z) * follow,
                )
            }
            current.hold = smoothed
            // 手势抓的肉放在捏合点下方（像捏在指尖）；手柄抓的肉握在手柄前方，
            // controllerGripPoint() 已含自己的偏移，不能再额外下移，否则会退到小臂位置
            val dropY = if (useController) 0f else HOLD_DROP_Y
            current.entity.components[TransformComponent::class.java]?.setPosition(
                Vector3(smoothed.x, smoothed.y - dropY, smoothed.z)
            )
        }

        // 握肉靠近老虎嘴：不用松手，老虎直接就着玩家的手叼走这一块（一次只喂这一块）
        val meatStage = current.entity.components[TransformComponent::class.java]?.position
        val meatWorld = world.toWorld(meatStage ?: current.home)
        val nearMouth = meatWorld.distanceTo(mouthWorld) < FEED_RADIUS ||
            (gripWorld != null && gripWorld.distanceTo(mouthWorld) < FEED_RADIUS)
        // 只认抓取来源自己的按住状态，避免另一种输入的抖动造成误松手
        val sourceStillActive = if (current.heldByController) controllerPinch else gesturePinch
        if (nearMouth && tiger.state != WhiteTiger.State.EAT) {
            val from = meatStage ?: current.home
            releaseGrabbedState(current)
            requestEat(current, from)
            return
        }

        if (sourceStillActive) return

        // 松开抓握：靠近嘴就直接喂（老虎还在嚼则进入队列），否则按手速抛出去
        val releaseFrom = meatStage ?: current.home
        releaseGrabbedState(current)
        if (nearMouth) {
            requestEat(current, releaseFrom)
            return
        }
        val speed = sqrt(
            handVelocity.x * handVelocity.x +
                handVelocity.y * handVelocity.y +
                handVelocity.z * handVelocity.z
        )
        if (speed > 0.9f) {
            // 抛出去：初速度 = 手速（略微放大），加一点上抛弧线
            val v = worldDirectionToStage(handVelocity)
            current.flying = true
            current.landing = null
            current.velocity = Vector3(
                v.x * 1.15f,
                v.y * 1.0f + 1.1f,
                v.z * 1.15f,
            )
            audio?.playThrow()
            tipText = "肉飞出去了！宫百万会低头把这一块叼起来吃"
        } else {
            // 慢慢松手：原地掉下去，老虎照样过来吃
            current.flying = true
            current.landing = null
            current.velocity = Vector3(0f, -0.4f, 0f)
            tipText = "肉掉在地上了，宫百万会过来捡这一块"
        }
    }

    /** 统一的抓肉入口：锁定这一块、记录抓取来源、播放音效 */
    private fun grabFood(item: FoodItem, heldByController: Boolean, gripWorld: Vector3) {
        item.held = true
        item.heldByController = heldByController
        item.flying = false
        item.eating = false
        item.landing = null
        item.velocity = Vector3(0f, 0f, 0f)
        item.hold = world.toStage(gripWorld)
        item.entity.components[TransformComponent::class.java]?.apply {
            scaleVector = Vector3(1f, 1f, 1f)
        }
        foodQueue.remove(item)
        hoveredFood = null
        grabbed = item
        holdingFood = true
        audio?.playChime()
        tipText = if (heldByController) {
            "激光抓住肉了：握稳伸到宫百万嘴边，或松开扳机把肉抛出去"
        } else {
            "抓住肉了：握在手里伸到宫百万嘴边，或者抬手抛到它面前"
        }
    }

    /** 松开 / 被投喂接管时清理抓取状态 */
    private fun releaseGrabbedState(item: FoodItem) {
        if (grabbed === item) {
            grabbed = null
            holdingFood = false
        }
        item.held = false
        item.heldByController = false
        item.hold = null
    }

    /**
     * 手柄握持锚点：沿手柄指向前移到拳头 / 手部前方，让肉看起来被握在手里、
     * 而不是贴在手腕或小臂处。偏移量按真机佩戴感受校准。
     */
    private fun controllerGripPoint(): Vector3? {
        val pos = pads.rightPos ?: pads.leftPos
        if (pos == null) return pads.handPoint()
        val forward = pads.rightForward ?: pads.leftForward
        return if (forward != null) {
            Vector3(
                pos.x + forward.x * CONTROLLER_HOLD_FORWARD,
                pos.y + forward.y * CONTROLLER_HOLD_FORWARD - CONTROLLER_HOLD_DROP,
                pos.z + forward.z * CONTROLLER_HOLD_FORWARD,
            )
        } else {
            pos
        }
    }

    /** 射线悬停肉排时给一个轻微放大反馈；移开后恢复 */
    private fun updateHover(target: FoodItem?) {
        if (hoveredFood === target) return
        hoveredFood?.entity?.components?.get(TransformComponent::class.java)?.let {
            it.scaleVector = Vector3(1f, 1f, 1f)
        }
        hoveredFood = target
        target?.entity?.components?.get(TransformComponent::class.java)?.let {
            it.scaleVector = Vector3(HOVER_SCALE, HOVER_SCALE, HOVER_SCALE)
        }
    }

    /**
     * 手柄世界射线 vs 每块肉的包围球。
     * 肉的实体原点就是肉排中心（子模型只做缩放），所以直接用实体坐标当球心，
     * 半径略大于肉排本身，方便玩家用激光瞄准。
     */
    private fun raycastFood(origin: Vector3, rawDirection: Vector3): RayHit? {
        val dirLength = sqrt(
            rawDirection.x * rawDirection.x +
                rawDirection.y * rawDirection.y +
                rawDirection.z * rawDirection.z
        )
        if (dirLength < 0.0001f) return null
        val dir = Vector3(
            rawDirection.x / dirLength,
            rawDirection.y / dirLength,
            rawDirection.z / dirLength,
        )
        var best: RayHit? = null
        for (item in foodEntities) {
            if (item.eaten || item.held || item.eating) continue
            val centerStage = item.entity.components[TransformComponent::class.java]?.position ?: item.home
            val center = world.toWorld(centerStage)
            val ox = origin.x - center.x
            val oy = origin.y - center.y
            val oz = origin.z - center.z
            val b = ox * dir.x + oy * dir.y + oz * dir.z
            val c = ox * ox + oy * oy + oz * oz - AIM_RADIUS * AIM_RADIUS
            val discriminant = b * b - c
            if (discriminant < 0f) continue
            val root = sqrt(discriminant)
            var t = -b - root
            if (t < 0f) t = -b + root
            if (t < 0f || t > RAY_MAX_DISTANCE) continue
            if (best == null || t < best.distance) {
                best = RayHit(
                    item,
                    Vector3(origin.x + dir.x * t, origin.y + dir.y * t, origin.z + dir.z * t),
                    t,
                )
            }
        }
        return best
    }

    /** 更新手柄射线端点的黄色小光球：命中肉时贴在命中点并变大，否则放在射线前方固定距离 */
    private fun updateControllerPointer() {
        val dot = pointerDot ?: return
        val ray = pads.ray()
        if (ray == null) {
            dot.enabled = false
            return
        }
        dot.enabled = true
        val hitPoint = controllerAimPoint
        val endPoint = hitPoint ?: Vector3(
            ray.first.x + ray.second.x * POINTER_FLOAT_DISTANCE,
            ray.first.y + ray.second.y * POINTER_FLOAT_DISTANCE,
            ray.first.z + ray.second.z * POINTER_FLOAT_DISTANCE,
        )
        val transform = dot.components[TransformComponent::class.java]
        transform?.setPosition(world.toStage(endPoint))
        val scale = if (controllerAimHit != null) POINTER_HIT_SCALE else POINTER_SCALE
        transform?.scaleVector = Vector3(scale, scale, scale)
    }

    /**
     * 请求老虎吃指定的一块肉。
     * 一次只锁定这一块：老虎空闲就立刻开吃；还在嚼上一块时进入 [foodQueue] 等待，
     * 其余肉排始终留在托盘上，绝不再每帧从所有肉里挑最近的。
     */
    private fun requestEat(item: FoodItem, from: Vector3) {
        if (item.eaten || item.eating) return
        item.held = false
        item.flying = false
        item.velocity = Vector3(0f, 0f, 0f)
        item.landing = Vector3(from.x, from.y, from.z)
        if (tiger.state != WhiteTiger.State.EAT) {
            startEatSession(item, from)
        } else if (foodQueue.none { it === item }) {
            foodQueue.add(item)
            tipText = "宫百万嘴里还嚼着，这块肉等它吃完就来叼"
        }
    }

    /** 把某一块肉锁定为当前这一口，并让老虎转向它开吃 */
    private fun startEatSession(item: FoodItem, from: Vector3) {
        foodQueue.remove(item)
        eatingFood = item
        item.eating = true
        item.landing = Vector3(from.x, from.y, from.z)
        tiger.eatAt(from)
        tipText = "宫百万叼住了肉，低头大口吃了起来"
    }

    /** 老虎吃完一口后接续队列里的下一块（在老虎状态已切回 IDLE 的下一帧调用） */
    private fun serveNextQueuedFood() {
        if (tiger.state == WhiteTiger.State.EAT) return
        val next = foodQueue.firstOrNull { !it.eaten && !it.held && !it.eating }
        if (next != null) {
            foodQueue.remove(next)
            val from = next.landing
                ?: next.entity.components[TransformComponent::class.java]?.position
                ?: next.home
            startEatSession(next, from)
        } else {
            eatingFood = null
        }
    }

    /** 唯一的肉块消耗出口：只隐藏、计数当前这一块，并清理它的进食 / 排队状态 */
    private fun consumeFood(item: FoodItem) {
        item.eaten = true
        item.eating = false
        item.held = false
        item.flying = false
        item.entity.enabled = false
        foodQueue.remove(item)
        if (eatingFood === item) eatingFood = null
        feedCount += 1
        audio?.playChuff()
    }

    /** 重置老虎时把没吃完的肉放回托盘（玩家手里正握着的那块除外） */
    private fun restoreFood(item: FoodItem) {
        if (item === grabbed) return
        item.eating = false
        item.held = false
        item.heldByController = false
        item.flying = false
        item.velocity = Vector3(0f, 0f, 0f)
        item.landing = null
        item.hold = null
        item.entity.enabled = true
        item.entity.components[TransformComponent::class.java]?.apply {
            setPosition(item.home)
            scaleVector = Vector3(1f, 1f, 1f)
        }
    }

    /** 肉块飞行 / 落地：重力积分；进食动画只搬运被锁定的那一块肉 */
    private fun updateFoodPhysics(dt: Float) {
        // 老虎低头把「当前这一口」沿弧线从手 / 落点抬到嘴边，抬到位才消耗这一块。
        // 注意：这里绝不能再扫描全部肉排，否则老虎一次进食会把另外两块也连带吃掉。
        val eating = eatingFood
        if (
            eating != null &&
            eating.eating &&
            tiger.state == WhiteTiger.State.EAT &&
            tiger.liftProgress > 0.01f
        ) {
            val mouthStage = world.toStage(world.toWorld(tiger.mouthWorldPosition()))
            val from = eating.landing
                ?: eating.entity.components[TransformComponent::class.java]?.position
                ?: eating.home
            val p = tiger.liftProgress
            val x = from.x + (mouthStage.x - from.x) * p
            val z = from.z + (mouthStage.z - from.z) * p
            val y = from.y + (mouthStage.y - from.y) * p +
                kotlin.math.sin(p * Math.PI.toFloat()) * 0.1f
            if (p > 0.985f) {
                consumeFood(eating)
            } else {
                eating.entity.components[TransformComponent::class.java]?.setPosition(Vector3(x, y, z))
            }
        }
        for (item in foodEntities) {
            if (item.eaten || item.held || item.eating) continue
            val transform = item.entity.components[TransformComponent::class.java] ?: continue
            if (!item.flying) {
                // 已经落地的肉停在落地点等老虎来吃，不能自己滑回托盘；
                // 只有没有落地点、却偏离托盘高度的肉才缓慢归位
                if (item.landing == null && kotlin.math.abs(transform.position.y - item.home.y) > 0.02f) {
                    val t = 0.06f
                    val position = transform.position
                    transform.setPosition(
                        Vector3(
                            position.x + (item.home.x - position.x) * t,
                            position.y + (item.home.y - position.y) * t,
                            position.z + (item.home.z - position.z) * t,
                        )
                    )
                }
                continue
            }
            val position = transform.position
            val velocity = item.velocity
            val next = Vector3(
                position.x + velocity.x * dt,
                position.y + velocity.y * dt,
                position.z + velocity.z * dt,
            )
            val nextVelocity = Vector3(velocity.x, velocity.y - 9.8f * dt, velocity.z)
            item.velocity = nextVelocity

            if (next.y <= groundHeightAt(next.x, next.z)) {
                val groundY = groundHeightAt(next.x, next.z)
                transform.setPosition(Vector3(next.x, groundY, next.z))
                transform.eulerAngles = EulerAngles(0f, (next.x * 173f) % 360f, 0f)
                item.flying = false
                item.velocity = Vector3(0f, 0f, 0f)
                val landing = Vector3(next.x, groundY, next.z)
                item.landing = landing
                audio?.playLand()
                // 只让老虎吃这一块；若它还在嚼上一块，这块会进队列等它吃完
                requestEat(item, landing)
            } else {
                transform.setPosition(next)
                transform.eulerAngles = EulerAngles(
                    next.x * 120f,
                    next.z * 120f,
                    0f,
                )
            }
        }
    }

    /** 老虎吃完后的反馈：肉在低头时已经被叼走，这里只舔嘴，并安排队列里的下一块 */
    private fun onTigerFinishedEating() {
        audio?.playLick()
        tipText = "宫百万把这一块肉吃干净了，还舔了舔嘴"
        pendingQueueServe = true
    }

    /**
     * 不同互动配不同音效：摸头呼噜、摸背低鸣、走动脚步声、进食咀嚼。
     * 呼噜 / 低鸣是循环音，手在头 / 背区域边界来回移动时区域判定会抖动，
     * 直接切换会把循环音反复销毁重建、每次都从开头播放，因此要求新区域稳定
     * [ZONE_LOOP_SWITCH_DELAY_MS] 毫秒后才真正切换。
     */
    private fun updateInteractionAudio(dt: Float) {
        val state = tiger.state
        val petting = state == WhiteTiger.State.PET
        if (petting) {
            val desiredZone = tiger.petZone
            val now = System.currentTimeMillis()
            when {
                loopPetZone == null -> {
                    loopPetZone = desiredZone
                    pendingLoopPetZone = null
                }
                desiredZone != loopPetZone -> {
                    if (pendingLoopPetZone != desiredZone) {
                        pendingLoopPetZone = desiredZone
                        pendingLoopZoneSinceMs = now
                    }
                    if (now - pendingLoopZoneSinceMs >= ZONE_LOOP_SWITCH_DELAY_MS) {
                        loopPetZone = desiredZone
                        pendingLoopPetZone = null
                    }
                }
                else -> pendingLoopPetZone = null
            }
            when (loopPetZone) {
                WhiteTiger.PetZone.HEAD -> {
                    audio?.startPurr()
                    audio?.stopHum()
                }
                WhiteTiger.PetZone.BODY, WhiteTiger.PetZone.RUMP -> {
                    audio?.startHum()
                    audio?.stopPurr()
                }
                null -> Unit
            }
        } else {
            loopPetZone = null
            pendingLoopPetZone = null
            audio?.stopPurr()
            audio?.stopHum()
        }

        if (state == WhiteTiger.State.EAT) audio?.startChew() else audio?.stopChew()
    }

    private fun updateHudText() {
        tigerStateText = when (tiger.state) {
            WhiteTiger.State.IDLE -> "待机中"
            WhiteTiger.State.EAT, WhiteTiger.State.FEED -> "正在进食"
            WhiteTiger.State.REACT -> when (tiger.trick) {
                WhiteTiger.Trick.SPIN -> "原地转圈"
                WhiteTiger.Trick.ROLL -> "侧翻打滚"
                WhiteTiger.Trick.HOP -> "蹦蹦跳跳"
                WhiteTiger.Trick.SHAKE -> "疯狂甩头"
                WhiteTiger.Trick.STRETCH -> "伸懒腰"
                WhiteTiger.Trick.NAP -> "趴下歇着"
                WhiteTiger.Trick.SNEEZE -> "打喷嚏"
                WhiteTiger.Trick.ANGRY -> "生气了"
                WhiteTiger.Trick.HAPPY -> "开心蹭你"
                WhiteTiger.Trick.LOOK_BACK -> "回头看"
                null -> "被碰到"
            }
            WhiteTiger.State.PET -> when (tiger.petZone) {
                WhiteTiger.PetZone.HEAD -> "眯眼享受摸头"
                WhiteTiger.PetZone.BODY -> "拱背回头看你的手"
                WhiteTiger.PetZone.RUMP -> "扭着屁股甩尾巴"
            }
        }
    }

    /** 世界坐标下的方向 → 场景内方向（只有旋转，没有平移） */
    private fun worldDirectionToStage(direction: Vector3): Vector3 {
        val origin = world.toStage(Vector3(0f, 0f, 0f))
        val tip = world.toStage(Vector3(direction.x, direction.y, direction.z))
        return Vector3(tip.x - origin.x, tip.y - origin.y, tip.z - origin.z)
    }

    fun dispose() {
        hands.stop()
        pads.stop()
        head.stop()
        audio?.stopAll()
        audio = null
        tiger.dispose()
        world.dispose()
        for (entity in props) runCatching { entity.destroy() }
        props.clear()
        foodEntities.clear()
        for (material in materials) runCatching { material.close() }
        materials.clear()
        for (mesh in meshes) runCatching { mesh.close() }
        meshes.clear()
        ready = false
        content = null
    }

    companion object {
        private const val TAG = "GongBaiwan"
        private const val MEAT_SCALE = 0.17f

        /** 肉落到木台上还是雪地上 */
        private fun groundHeightAt(x: Float, z: Float): Float {
            val dx = x - ChristmasWorld.ARENA_CENTER_X
            val dz = z - ChristmasWorld.ARENA_CENTER_Z
            val onArena = dx * dx + dz * dz <= ChristmasWorld.ARENA_RADIUS * ChristmasWorld.ARENA_RADIUS
            return if (onArena) ChristmasWorld.ARENA_TOP + 0.02f else GROUND_Y
        }

        /** 雪地地面（场景内坐标）的高度，肉落到这里就停 */
        private const val GROUND_Y = 0.12f

        /** 手柄左摇杆的移动速度（米每秒） */
        private const val MOVE_SPEED = 1.1f

        /** 手柄右摇杆的转向速度（弧度每秒） */
        private const val TURN_SPEED = 1.6f

        /** 抚摸循环音（呼噜 / 低鸣）切换区域所需的稳定时间（毫秒） */
        private const val ZONE_LOOP_SWITCH_DELAY_MS = 280L

        /** 抓肉时捏合点与肉排的最大距离（米） */
        private const val GRAB_RADIUS = 0.34f

        /** 手势捏合按下阈值（超过才进入抓握） */
        private const val PINCH_ON_THRESHOLD = 0.62f

        /** 手势捏合松开阈值（低于才松手，与按下形成迟滞，防止抖动脱手） */
        private const val PINCH_OFF_THRESHOLD = 0.38f

        /** 手柄扳机按下阈值 */
        private const val TRIGGER_ON_THRESHOLD = 0.6f

        /** 手柄扳机松开阈值（扳机值在 0.35~0.6 之间时保持抓住） */
        private const val TRIGGER_OFF_THRESHOLD = 0.35f

        /** 握肉靠近虎嘴到多近算投喂（米） */
        private const val FEED_RADIUS = 0.5f

        /** 持肉跟随平滑系数（越大越跟手） */
        private const val HOLD_FOLLOW = 0.55f

        /** 手柄持肉跟随系数（手柄数据稳，可以更跟手） */
        private const val HOLD_FOLLOW_PAD = 0.85f

        /** 肉排在捏合点下方的距离（米），模拟握在手心 */
        private const val HOLD_DROP_Y = 0.045f

        /** 手柄握持点沿射线前进的距离（米）：从手柄追踪原点前移到手部 / 拳头前方 */
        private const val CONTROLLER_HOLD_FORWARD = 0.37f

        /** 手柄握持点向下的偏移（米）：与手柄同高，不再额外下压，避免肉退到小臂位置 */
        private const val CONTROLLER_HOLD_DROP = 0f

        /** 手柄激光瞄准肉排的吸附半径（米，略大于肉排，方便选取） */
        private const val AIM_RADIUS = 0.22f

        /** 手柄射线最大有效距离（米） */
        private const val RAY_MAX_DISTANCE = 3.0f

        /** 射线悬停时肉排的放大倍数 */
        private const val HOVER_SCALE = 1.18f

        /** 射线指针光球平时的直径缩放（米） */
        private const val POINTER_SCALE = 0.022f

        /** 射线命中肉排时光球的放大缩放（米） */
        private const val POINTER_HIT_SCALE = 0.045f

        /** 未命中任何东西时，指针光球放在射线前方多远（米） */
        private const val POINTER_FLOAT_DISTANCE = 1.6f

        /** 碰到老虎时轮流放的动作（10 个，尽量每个都出现过） */
        private val TRICKS = listOf(
            WhiteTiger.Trick.SPIN,
            WhiteTiger.Trick.SHAKE,
            WhiteTiger.Trick.HOP,
            WhiteTiger.Trick.STRETCH,
            WhiteTiger.Trick.LOOK_BACK,
            WhiteTiger.Trick.ROLL,
            WhiteTiger.Trick.SNEEZE,
            WhiteTiger.Trick.HAPPY,
            WhiteTiger.Trick.ANGRY,
            WhiteTiger.Trick.NAP,
        )
    }
}
