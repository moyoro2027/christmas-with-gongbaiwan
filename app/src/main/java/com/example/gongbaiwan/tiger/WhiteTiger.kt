package com.example.gongbaiwan.tiger

import android.util.Log
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PrimitiveSphereTopology
import com.pico.spatial.core.ecs.resource.SphereOption
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * 白虎「宫百万」：整只模型来自 PICO AI Generation Service 生成的 white_tiger.glb
 * （19280 面，1 材质 3 贴图，头朝模型 +X），挂在「地面 → 身体枢轴 → 颈部枢轴 → 头部枢轴」几层上，
 * 用代码驱动整体动作。
 *
 * 模型是单体网格（没有骨骼），所以腿不能单独动；为了保住这个更像真老虎的形态，
 * 动作全部通过枢轴实现，并且**停在场地中间不动**：
 * - 待机：呼吸起伏、慢慢张望、身体轻微晃动
 * - 摸头：只有脑袋偏过来蹭手、抬头看手、眯眼呼噜
 * - 摸背：身体朝手转一点、回头看你摸的地方
 * - 摸屁股：屁股左右扭、头扭回去看
 * - 进食：以颈部为轴低头咀嚼，再抬头舔嘴
 */
class WhiteTiger {

    enum class State { IDLE, PET, FEED, EAT, REACT }

    /** 手摸到的是哪个部位，决定老虎怎么回应 */
    enum class PetZone { HEAD, BODY, RUMP }

    /** 被碰到时可能做出的搞笑动作 */
    enum class Trick {
        SPIN,       // 原地转一圈
        ROLL,       // 侧翻打滚
        HOP,        // 原地跳一下
        SHAKE,      // 大幅度甩头
        STRETCH,    // 前爪伏低、伸懒腰
        NAP,        // 趴下眯一会儿
        SNEEZE,     // 打喷嚏
        ANGRY,      // 被摸烦了，生气低吼
        HAPPY,      // 蹭你、冒爱心
        LOOK_BACK,  // 扭身回头看
    }

    companion object {
        private const val TAG = "GongBaiwan"

        /** 抬高到木台台面，别让脚陷进台子里 */
        private const val BASE_LIFT = 0.42f

        /** 生成模型包围盒：长 1.0（X）、高 0.544（Y）、宽 0.25（Z） */
        private const val MODEL_SCALE = 1.85f
        private const val MODEL_HALF_HEIGHT = 0.272f * MODEL_SCALE

        /** 身体中心相对根节点的高度（根节点就站在台面上） */
        private const val BODY_CENTER_Y = MODEL_HALF_HEIGHT

        /** 爱心未显示时的缩放 */
        private const val HIDDEN_SCALE = 0.0001f
    }

    /** 老虎所在位置（木台中心的空地，站在原地不动） */
    var origin = Vector3(0f, 0f, -1.95f)

    var position = Vector3(0f, 0f, -1.95f)
        private set

    /** 0~1：低头把肉叼起来的进度，体验层用它把地上的肉抬到嘴边 */
    var liftProgress = 0f
        private set

    /** 摆到指定位置（场景这边的 TIGER_POS 是唯一真值） */
    fun placeAt(pos: Vector3) {
        origin = Vector3(pos.x, 0f, pos.z)
        position = Vector3(pos.x, 0f, pos.z)
        applyRootTransform()
    }

    /** 朝向（弧度，0 表示面向 +Z） */
    private var heading = 0f

    /** 当前动作状态 */
    var state: State = State.IDLE
        private set

    /** 手摸到的是哪个部位 */
    var petZone: PetZone = PetZone.HEAD
        private set

    /** 被摸之后的「开心值」 */
    var happiness: Float = 0f
        private set

    /** 吃到肉时回调（让体验层收掉地上的肉、播放舔嘴声） */
    var onFoodEaten: (() -> Unit)? = null

    private var stateTime = 0f
    private var time = 0f

    /** 手从哪一侧摸过来（-1 左 / +1 右），决定头往哪边转 */
    private var petSide = 1f

    /** 手在虎头上方还是下方：>0 表示手在上方，老虎会抬头看 */
    private var petLookUp = 0f

    /** 想吃的东西在哪（只转头低头，不会走过去） */
    private var foodTarget: Vector3? = null

    /** 进食时身体朝食物转多少（相对朝向，最大 ±32°） */
    private var eatTurnYaw = 0f

    /** 进食转头期间根节点朝向的起止值（让整只老虎沿最短弧面向食物） */
    private var eatFromHeading = 0f
    private var eatTargetHeading = 0f

    private var root: Entity? = null
    private lateinit var bodyPivot: Entity
    private lateinit var neckPivot: Entity
    private lateinit var headPivot: Entity

    /** 当前正在做的搞笑动作 */
    var trick: Trick? = null
        private set

    private var poseRoll = 0f
    private var poseLift = 0f
    private var trickHeading = 0f

    /** 抚摸时冒出的爱心，作为「回应」的即时反馈 */
    private val hearts = mutableListOf<Entity>()
    /** 生气时冒的「怒气」图标 */
    private val angerIcons = mutableListOf<Entity>()
    /** 转圈 / 跳跃时冒的星星 */
    private val starIcons = mutableListOf<Entity>()
    private var heartTimer = 0f

    /** 模型实例面数，构建完成后写入，方便在日志里核对 2 万面上限 */
    var triangleCount = 0
        private set

    /**
     * @param addToScene 把整只老虎挂进场景的方式（传送到别处时需要挂在会一起移动的场景根节点上）
     */
    suspend fun build(viewContent: SpatialViewContent, addToScene: ((Entity) -> Unit)? = null) {
        val template = try {
            Entity.loadSuspend("asset://models/white_tiger.glb")
        } catch (t: Throwable) {
            Log.e(TAG, "load white_tiger.glb failed", t)
            null
        }

        val tigerRoot = Entity()
        tigerRoot.setName("WhiteTiger")
        tigerRoot.components.set(TransformComponent())
        root = tigerRoot
        applyRootTransform()

        bodyPivot = newPivot(tigerRoot, Vector3(0f, BODY_CENTER_Y, 0f))
        // 颈部枢轴放在头颈交界（按模型网格实测：头部中心在局部 X≈0.39、Y≈0.10 处）
        neckPivot = newPivot(bodyPivot, Vector3(0f, 0.12f, 0.50f))
        headPivot = newPivot(neckPivot, Vector3(0f, 0.02f, 0.22f))

        buildHearts(tigerRoot)
        buildTrickIcons(tigerRoot)

        if (template != null) {
            val model = template.clone()
            if (model != null) {
                model.components[TransformComponent::class.java]?.apply {
                    // 抵消颈部枢轴的偏移，让模型保持原位；模型头朝 +X，转到 +Z 面向玩家
                    setPosition(Vector3(0f, -0.12f, -0.50f))
                    setEulerAngles(EulerAngles(0f, -90f, 0f))
                    setScaleVector(Vector3(MODEL_SCALE, MODEL_SCALE, MODEL_SCALE))
                }
                neckPivot.addChild(model)
            }
            triangleCount = model?.let { countTriangles(it) } ?: 0
        }

        // 子节点全部挂好后再整体入场景
        if (addToScene != null) addToScene(tigerRoot) else viewContent.addEntity(tigerRoot)
        Log.i(TAG, "tiger model tris=$triangleCount (limit 20000), scale=$MODEL_SCALE")
    }

    /** 爱心：优先用 AI 生成的心形模型，加载失败才退回「两球 + 倒锥」拼的心 */
    private suspend fun buildHearts(parent: Entity) {
        val template = runCatching { Entity.loadSuspend("asset://models/heart.glb") }.getOrNull()
        if (template != null) {
            repeat(3) {
                val heart = Entity()
                heart.components.set(TransformComponent().apply {
                    position = Vector3(0f, -10f, 0f)
                    scaleVector = Vector3(HIDDEN_SCALE, HIDDEN_SCALE, HIDDEN_SCALE)
                })
                parent.addChild(heart)
                template.clone()?.let { model ->
                    model.components[TransformComponent::class.java]?.apply {
                        setScaleVector(Vector3(1f, 1f, 1f))
                    }
                    heart.addChild(model)
                }
                hearts.add(heart)
            }
            return
        }

        val heartMesh = MeshResource.createSphere(
            SphereOption(1f).setTopology(PrimitiveSphereTopology.ICOSAHEDRON)
        ).also { it.toGlobal() }
        val heartCone = MeshResource.createCone(1f, 1f).also { it.toGlobal() }
        val heartMat = UnlitMaterial.create(BlendingMode.OPAQUE).also {
            it.setBaseColor(Color4(1f, 0.36f, 0.52f, 1f))
            it.toGlobal()
        }
        repeat(3) {
            val heart = Entity()
            heart.components.set(TransformComponent().apply {
                position = Vector3(0f, -10f, 0f)
                scaleVector = Vector3(HIDDEN_SCALE, HIDDEN_SCALE, HIDDEN_SCALE)
            })
            parent.addChild(heart)

            listOf(-0.2f, 0.2f).forEach { dx ->
                val lobe = Entity()
                lobe.components.set(TransformComponent().apply {
                    position = Vector3(dx, 0.12f, 0f)
                    scaleVector = Vector3(0.34f, 0.34f, 0.34f)
                })
                lobe.components.set(ModelComponent(heartMesh, heartMat))
                heart.addChild(lobe)
            }
            val tip = Entity()
            tip.components.set(TransformComponent().apply {
                position = Vector3(0f, -0.12f, 0f)
                eulerAngles = EulerAngles(0f, 0f, 180f)
                scaleVector = Vector3(0.62f, 0.5f, 0.62f)
            })
            tip.components.set(ModelComponent(heartCone, heartMat))
            heart.addChild(tip)

            hearts.add(heart)
        }
    }

    private fun countTriangles(entity: Entity): Int {
        var sum = 0
        val model = entity.components[ModelComponent::class.java]
        if (model != null) {
            val mesh = runCatching { model.mesh }.getOrNull()
            if (mesh != null) sum += runCatching { mesh.getTriangleCount() }.getOrDefault(0)
        }
        for (child in entity.getChildren()) {
            sum += countTriangles(child)
        }
        return sum
    }

    private fun newPivot(parent: Entity, localPosition: Vector3): Entity {
        val entity = Entity()
        entity.components.set(TransformComponent().apply { position = localPosition })
        parent.addChild(entity)
        return entity
    }

    // ---------------- 交互接口 ----------------

    /** 场景内偏移 → 世界坐标（跟着朝向一起转） */
    private fun offsetToWorld(ox: Float, y: Float, oz: Float): Vector3 {
        val c = cos(heading)
        val s = sin(heading)
        return Vector3(position.x + ox * c + oz * s, y, position.z - ox * s + oz * c)
    }

    /** 头部在世界空间的位置（摸头判定用） */
    fun headWorldPosition(): Vector3 =
        offsetToWorld(0.01f, BASE_LIFT + BODY_CENTER_Y + 0.19f, 0.72f)

    /** 嘴部在世界空间的位置（投喂判定用） */
    fun mouthWorldPosition(): Vector3 =
        offsetToWorld(0f, BASE_LIFT + BODY_CENTER_Y + 0.09f, 0.82f)

    /** 身体中心（抚摸判定用） */
    fun bodyWorldPosition(): Vector3 =
        offsetToWorld(0f, BASE_LIFT + BODY_CENTER_Y, 0f)

    /** 屁股（尾巴根部）位置 */
    fun rumpWorldPosition(): Vector3 =
        offsetToWorld(0f, BASE_LIFT + BODY_CENTER_Y + 0.05f, -0.62f)

    /** 身体中轴（尾根 → 肩）：摸身体时按到这条线的距离判定 */
    fun spineWorldPoints(): Pair<Vector3, Vector3> = Pair(
        offsetToWorld(0f, BASE_LIFT + BODY_CENTER_Y, -0.60f),
        offsetToWorld(0f, BASE_LIFT + BODY_CENTER_Y + 0.05f, 0.55f),
    )

    /** 老虎当前朝向（弧度） */
    fun currentHeading(): Float = heading

    /**
     * 被抚摸。[zone] 决定反应：
     * 摸头只有脑袋动、摸背身体侧过来回头、摸屁股扭屁股回头看你。
     */
    fun pet(zone: PetZone, side: Float = 1f, lookUp: Float = 0f) {
        if (state == State.EAT) return
        if (state != State.PET) {
            state = State.PET
            stateTime = 0f
            heartTimer = 0f
        }
        petZone = zone
        petSide = if (side < 0f) -1f else 1f
        petLookUp = lookUp.coerceIn(-1f, 1f)
        happiness = 1f
    }

    /** 直接喂到嘴边（玩家把肉送到嘴前松手） */
    fun feed() {
        eatTurnYaw = 0f
        foodTarget = null
        eatFromHeading = heading
        eatTargetHeading = heading
        startEat()
    }

    /** 有肉落在附近：整个老虎沿最短弧转向肉，再低头把肉叼起来吃 */
    fun eatAt(target: Vector3) {
        if (state == State.EAT) return
        foodTarget = target
        // 不再把转头限制在 ±32°：肉在侧面甚至侧后方时，
        // 直接让根节点转向食物方向，嘴才能够得到肉排
        val desired = atan2(target.x - position.x, target.z - position.z)
        var relative = desired - heading
        while (relative > PI.toFloat()) relative -= 2f * PI.toFloat()
        while (relative < -PI.toFloat()) relative += 2f * PI.toFloat()
        eatFromHeading = heading
        eatTargetHeading = heading + relative
        eatTurnYaw = 0f
        startEat()
    }

    private fun startEat() {
        state = State.EAT
        stateTime = 0f
        liftProgress = 0f
        happiness = 1f
    }

    /** 被碰到时做一段搞笑动作（转圈、打滚、跳、甩头…） */
    fun playTrick(next: Trick) {
        if (state == State.EAT) return
        trick = next
        trickHeading = heading
        state = State.REACT
        stateTime = 0f
        heartTimer = 0f
        // 生气不涨开心值，其他动作都算开心
        happiness = if (next == Trick.ANGRY) 0f else 1f
    }

    private fun trickDuration(): Float = when (trick) {
        Trick.NAP -> 2.6f
        Trick.SPIN, Trick.ROLL -> 2.1f
        Trick.STRETCH, Trick.LOOK_BACK -> 1.9f
        Trick.HAPPY -> 2.0f
        else -> 1.5f
    }

    /** 把老虎挪到新位置（按钮调整站位用），会同步更新根节点 */
    fun moveTo(target: Vector3) {
        position = Vector3(target.x, 0f, target.z)
        origin = position
        applyRootTransform()
    }

    /** 相对当前位置挪一点 */
    fun moveBy(dx: Float, dz: Float) {
        moveTo(Vector3(position.x + dx, 0f, position.z + dz))
    }

    /**
     * 按钮一键复位：回到指定位置、面朝 +Z，立刻退出进食 / 抚摸 / 耍把戏等临时状态，
     * 所有枢轴姿态由下一帧的待机逻辑重新写入。
     */
    fun resetTo(pos: Vector3) {
        position = Vector3(pos.x, 0f, pos.z)
        origin = Vector3(pos.x, 0f, pos.z)
        heading = 0f
        eatFromHeading = 0f
        eatTargetHeading = 0f
        eatTurnYaw = 0f
        foodTarget = null
        liftProgress = 0f
        trick = null
        trickHeading = 0f
        poseRoll = 0f
        poseLift = 0f
        petZone = PetZone.HEAD
        happiness = 0f
        state = State.IDLE
        stateTime = 0f
        applyRootTransform()
    }

    fun update(dt: Float) {
        time += dt
        stateTime += dt
        happiness = (happiness - dt * 0.35f).coerceIn(0f, 1f)

        when (state) {
            State.IDLE -> updateIdle()
            State.PET -> updatePet()
            State.EAT, State.FEED -> updateEat()
            State.REACT -> updateReact()
        }
        applyRootTransform()
        updateHearts(dt)
    }

    /** 待机：呼吸、慢慢张望、身体轻微晃动（站在原地不动） */
    private fun updateIdle() {
        val breathe = sin(time * 1.2f)
        // 每 5 秒换一个「看的方向」，比单纯正弦更像真的在观察环境
        val lookPhase = (time / 5f).toInt()
        val lookTarget = when (lookPhase % 3) {
            0 -> 18f
            1 -> -22f
            else -> 6f
        }
        val lookProgress = smooth(0f, 1.4f, time % 5f)
        val lookYaw = lookTarget * lookProgress
        // 偶尔低头嗅一下地面
        val sniffCycle = time % 11f
        val sniff = if (sniffCycle in 7f..9f) sin(smooth(7f, 7.6f, sniffCycle) * PI.toFloat()) else 0f

        bodyPivot.setEuler(EulerAngles(0f, sin(time * 0.3f) * 3.5f, sin(time * 0.45f) * 2.2f))
        bodyPivot.setScale(Vector3(1f, 1f + breathe * 0.022f, 1f))
        bodyPivot.setPositionY(BODY_CENTER_Y + breathe * 0.006f)
        neckPivot.setEuler(
            EulerAngles(
                sin(time * 0.55f) * 1.6f + sniff * 12f,
                lookYaw + sin(time * 0.21f) * 3f,
                sin(time * 0.33f) * 1.5f,
            )
        )
        headPivot.setEuler(
            EulerAngles(
                sin(time * 0.8f) * 2f + sniff * 8f,
                lookYaw * 0.45f + sin(time * 0.37f) * 4f,
                sin(time * 0.5f) * 3f,
            )
        )
    }

    /** 被摸：按摸到的部位做不同反应（入场有 0.3s 缓入，不会突然甩头） */
    private fun updatePet() {
        val ease = smooth(0f, 0.3f, stateTime)
        // 呼噜的微震：高频小幅，贴在手上的那种感觉
        val purr = sin(time * 26f) * 0.55f
        val bob = sin(time * 2.1f)
        val side = petSide
        when (petZone) {
            PetZone.HEAD -> {
                // 只有脑袋动：偏头靠向手掌、抬头看手、跟着节奏轻轻顶手心
                bodyPivot.setEuler(EulerAngles(-1.2f * ease, side * 1.5f * ease, 0f))
                bodyPivot.setScale(Vector3(1f, 1f + bob * 0.006f, 1f))
                bodyPivot.setPositionY(BODY_CENTER_Y + purr * 0.0016f)
                neckPivot.setEuler(
                    EulerAngles(
                        (-5f - petLookUp * 9f + bob * 1.5f) * ease,
                        side * 13f * ease,
                        side * -3f * ease,
                    )
                )
                headPivot.setEuler(
                    EulerAngles(
                        (-4f + bob * 2f) * ease + purr,
                        (side * 9f + bob * 2f) * ease,
                        side * 8f * ease,
                    )
                )
            }

            PetZone.BODY -> {
                // 身体朝手转一点，回头看你摸的地方
                bodyPivot.setEuler(EulerAngles(-2.5f * ease, (side * 5f + bob * 1.2f) * ease, 0f))
                bodyPivot.setScale(Vector3(1f, 1f + bob * 0.008f, 1f))
                bodyPivot.setPositionY(BODY_CENTER_Y + 0.008f * ease)
                neckPivot.setEuler(
                    EulerAngles(
                        -2f * ease,
                        (side * 32f + bob * 2f) * ease,
                        side * -5f * ease,
                    )
                )
                headPivot.setEuler(
                    EulerAngles(
                        (-5f - petLookUp * 7f) * ease + purr * 0.6f,
                        side * 15f * ease,
                        side * 5f * ease,
                    )
                )
            }

            PetZone.RUMP -> {
                // 屁股被摸：身体左右扭、头扭回去看
                bodyPivot.setEuler(EulerAngles(-1f * ease, bob * 7f * ease, bob * 2.5f * ease))
                bodyPivot.setScale(Vector3(1f, 1f, 1f))
                bodyPivot.setPositionY(BODY_CENTER_Y + 0.004f * ease)
                neckPivot.setEuler(
                    EulerAngles(-3f * ease, (side * 46f + bob * 4f) * ease, side * -6f * ease)
                )
                headPivot.setEuler(
                    EulerAngles((-2f + bob) * ease + purr, (side * 16f + bob * 3f) * ease, side * 4f * ease)
                )
            }
        }

        if (stateTime > 1.1f && happiness < 0.02f) {
            state = State.IDLE
            stateTime = 0f
            liftProgress = 0f
        }
    }

    /**
     * 吃东西：先转头对准肉 → 低头叼起来 → 咀嚼 → 抬头舔嘴。
     * [liftProgress] 在「叼起来」这一段从 0 涨到 1，体验层据此把肉沿弧线送到嘴边。
     */
    private fun updateEat() {
        val t = stateTime
        val turn = smooth(0f, 0.45f, t)
        val dip = smooth(0.4f, 0.95f, t) * (1f - smooth(2.65f, 3.1f, t))
        val chew = if (t in 0.95f..2.55f) sin(t * 13f) * 3.4f else 0f
        val lick = if (t in 2.65f..3.25f) sin((t - 2.65f) * 10f) * 4f else 0f
        liftProgress = smooth(0.5f, 1.05f, t)

        // 前 0.45 秒整个虎身沿最短弧转到食物方向，之后低头开吃
        heading = eatFromHeading + (eatTargetHeading - eatFromHeading) * turn

        bodyPivot.setEuler(EulerAngles(1.4f * dip, eatTurnYaw * turn, 0f))
        bodyPivot.setScale(Vector3(1f, 1f - dip * 0.01f, 1f))
        bodyPivot.setPositionY(BODY_CENTER_Y - 0.03f * dip)
        neckPivot.setEuler(EulerAngles(18f * dip + chew, eatTurnYaw * turn * 0.5f, 0f))
        headPivot.setEuler(EulerAngles(10f * dip + chew * 1.3f, lick, 0f))

        if (t > 3.3f) {
            foodTarget = null
            eatTurnYaw = 0f
            eatFromHeading = heading
            eatTargetHeading = heading
            liftProgress = 0f
            onFoodEaten?.invoke()
            state = State.IDLE
            stateTime = 0f
        }
    }

    /** 被碰到时的一段搞笑反应：动作幅度大，看着好玩 */
    private fun updateReact() {
        val t = stateTime
        val dur = trickDuration()
        val p = (t / dur).coerceIn(0f, 1f)
        val wave = kotlin.math.sin(p * PI.toFloat())

        poseRoll = 0f
        poseLift = 0f
        bodyPivot.setEuler(EulerAngles(0f, 0f, 0f))
        bodyPivot.setScale(Vector3(1f, 1f, 1f))
        bodyPivot.setPositionY(BODY_CENTER_Y)
        neckPivot.setEuler(EulerAngles(0f, 0f, 0f))
        headPivot.setEuler(EulerAngles(0f, 0f, 0f))

        when (trick) {
            WhiteTiger.Trick.SPIN -> {
                // 原地转一整圈
                heading = trickHeading + p * 2f * PI.toFloat()
                poseLift = wave * 0.06f
                neckPivot.setEuler(EulerAngles(-3f * wave, 0f, 0f))
            }

            WhiteTiger.Trick.ROLL -> {
                // 侧翻打滚：整只绕前后轴转一圈，中间还会弹起来一点
                poseRoll = p * 360f
                poseLift = wave * 0.24f
                neckPivot.setEuler(EulerAngles(6f * wave, 0f, 0f))
            }

            WhiteTiger.Trick.HOP -> {
                // 连跳两下
                poseLift = kotlin.math.abs(kotlin.math.sin(p * 2f * PI.toFloat())) * 0.2f
                neckPivot.setEuler(EulerAngles(-8f * wave, 0f, 0f))
                headPivot.setEuler(EulerAngles(-6f * wave, 0f, 0f))
            }

            WhiteTiger.Trick.SHAKE -> {
                // 大幅度甩头，水都要甩出来的那种
                val shake = kotlin.math.sin(t * 22f) * 32f * (1f - p)
                neckPivot.setEuler(EulerAngles(0f, shake, 0f))
                headPivot.setEuler(EulerAngles(-2f, shake * 0.5f, shake * 0.3f))
            }

            WhiteTiger.Trick.STRETCH -> {
                // 伸懒腰：前身压下去，屁股翘起来
                bodyPivot.setEuler(EulerAngles(9f * wave, 0f, 0f))
                bodyPivot.setPositionY(BODY_CENTER_Y - 0.05f * wave)
                neckPivot.setEuler(EulerAngles(-20f * wave, 0f, 0f))
                headPivot.setEuler(EulerAngles(-10f * wave, 0f, 0f))
            }

            WhiteTiger.Trick.NAP -> {
                // 趴下眯一会儿
                bodyPivot.setPositionY(BODY_CENTER_Y - 0.08f * wave)
                bodyPivot.setScale(Vector3(1f, 1f - 0.05f * wave, 1f))
                neckPivot.setEuler(EulerAngles(14f * wave, 0f, 0f))
                headPivot.setEuler(EulerAngles(10f * wave, 0f, 0f))
            }

            WhiteTiger.Trick.SNEEZE -> {
                // 打喷嚏：前后猛抖几下
                val jitter = kotlin.math.sin(t * 30f) * 7f * (1f - p)
                neckPivot.setEuler(EulerAngles(jitter - 6f * wave, 0f, 0f))
                headPivot.setEuler(EulerAngles(jitter, 0f, jitter * 0.4f))
                poseLift = 0.02f * wave
            }

            WhiteTiger.Trick.ANGRY -> {
                // 生气：低头、身子抖、怒吼
                bodyPivot.setEuler(EulerAngles(4f * wave, 0f, kotlin.math.sin(t * 26f) * 1.6f))
                bodyPivot.setPositionY(BODY_CENTER_Y - 0.02f * wave)
                neckPivot.setEuler(EulerAngles(12f * wave, kotlin.math.sin(t * 18f) * 6f, 0f))
                headPivot.setEuler(EulerAngles(8f * wave, 0f, kotlin.math.sin(t * 20f) * 5f))
            }

            WhiteTiger.Trick.HAPPY -> {
                // 开心：偏头蹭手、轻微跳跃
                poseLift = kotlin.math.abs(kotlin.math.sin(p * 3f * PI.toFloat())) * 0.05f
                neckPivot.setEuler(EulerAngles(-6f * wave, 12f * wave, -4f * wave))
                headPivot.setEuler(EulerAngles(-4f * wave, 10f * wave, 9f * wave))
            }

            WhiteTiger.Trick.LOOK_BACK -> {
                // 扭回身子看你
                bodyPivot.setEuler(EulerAngles(0f, 10f * wave, 0f))
                neckPivot.setEuler(EulerAngles(-3f * wave, 62f * wave, 0f))
                headPivot.setEuler(EulerAngles(0f, 14f * wave, 4f * wave))
            }

            null -> Unit
        }

        if (t >= dur) {
            trick = null
            state = State.IDLE
            stateTime = 0f
            poseRoll = 0f
            poseLift = 0f
            heading = trickHeading
        }
    }

    private fun applyRootTransform() {
        val tigerRoot = root ?: return
        val transform = tigerRoot.components[TransformComponent::class.java] ?: return
        val logicalPosition = position
        transform.position = Vector3(logicalPosition.x, BASE_LIFT + poseLift, logicalPosition.z)
        transform.eulerAngles = EulerAngles(0f, heading * 57.29578f, poseRoll)
    }

    private fun updateHearts(dt: Float) {
        val react = state == State.REACT
        val showHeart = state == State.PET || (state == State.EAT && stateTime > 1.4f) ||
            (react && trick == WhiteTiger.Trick.HAPPY)
        val showAnger = react && trick == WhiteTiger.Trick.ANGRY
        val showStar = react && (trick == WhiteTiger.Trick.SPIN || trick == WhiteTiger.Trick.ROLL ||
            trick == WhiteTiger.Trick.HOP || trick == WhiteTiger.Trick.STRETCH)

        if (!showHeart && !showAnger && !showStar) {
            if (heartTimer != 0f) {
                heartTimer = 0f
                (hearts + angerIcons + starIcons).forEach { hideHeart(it) }
            }
            return
        }
        heartTimer += dt

        fun drive(icons: List<Entity>, visible: Boolean, size: Float, side: Float) {
            icons.forEachIndexed { index, icon ->
                if (!visible) {
                    hideHeart(icon)
                    return@forEachIndexed
                }
                val t = ((heartTimer / 1.6f) + index / icons.size.toFloat()) % 1f
                val s = (sin(t * PI.toFloat()) * size).coerceAtLeast(HIDDEN_SCALE)
                icon.components[TransformComponent::class.java]?.apply {
                    position = Vector3(
                        side * (0.06f + t * 0.16f),
                        BODY_CENTER_Y + 0.34f + t * 0.5f,
                        0.5f + t * 0.16f,
                    )
                    scaleVector = Vector3(s, s, s)
                    eulerAngles = EulerAngles(0f, t * 220f, 0f)
                }
            }
        }

        drive(hearts, showHeart, 0.09f, petSide)
        drive(angerIcons, showAnger, 0.13f, -petSide)
        drive(starIcons, showStar, 0.07f, petSide)
    }

    /** 3D 心情图标：生气时冒红色「怒气叉」、转圈跳跃时冒金色星星 */
    private fun buildTrickIcons(parent: Entity) {
        val bar = MeshResource.createBox(Vector3(1f, 1f, 1f), 0f).also { it.toGlobal() }
        val angerMat = UnlitMaterial.create(BlendingMode.OPAQUE).also {
            it.setBaseColor(Color4(0.95f, 0.18f, 0.2f, 1f))
            it.toGlobal()
        }
        val starMat = UnlitMaterial.create(BlendingMode.OPAQUE).also {
            it.setBaseColor(Color4(1f, 0.86f, 0.28f, 1f))
            it.toGlobal()
        }

        fun crossed(target: MutableList<Entity>, material: UnlitMaterial) {
            repeat(3) {
                val icon = Entity()
                icon.components.set(TransformComponent().apply {
                    position = Vector3(0f, -10f, 0f)
                    scaleVector = Vector3(HIDDEN_SCALE, HIDDEN_SCALE, HIDDEN_SCALE)
                })
                parent.addChild(icon)
                // 两根交叉的短棒，做成一个立体的「X」/ 星星
                listOf(45f, -45f).forEach { angle ->
                    val stick = Entity()
                    stick.components.set(TransformComponent().apply {
                        eulerAngles = EulerAngles(0f, 0f, angle)
                        scaleVector = Vector3(0.16f, 0.045f, 0.045f)
                    })
                    stick.components.set(ModelComponent(bar, material))
                    icon.addChild(stick)
                }
                target.add(icon)
            }
        }

        crossed(angerIcons, angerMat)
        crossed(starIcons, starMat)
    }

    private fun hideHeart(heart: Entity) {
        heart.components[TransformComponent::class.java]?.apply {
            position = Vector3(0f, -10f, 0f)
            scaleVector = Vector3(HIDDEN_SCALE, HIDDEN_SCALE, HIDDEN_SCALE)
        }
    }

    private fun smooth(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun Entity.setEuler(euler: EulerAngles) {
        components[TransformComponent::class.java]?.eulerAngles = euler
    }

    private fun Entity.setScale(scale: Vector3) {
        components[TransformComponent::class.java]?.scaleVector = scale
    }

    private fun Entity.setPositionY(y: Float) {
        val transform = components[TransformComponent::class.java] ?: return
        transform.position = Vector3(transform.position.x, y, transform.position.z)
    }

    fun dispose() {
        runCatching { root?.destroy() }
        root = null
        hearts.clear()
    }
}
