package com.example.gongbaiwan.scene

import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.PointLightComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.PrimitiveSphereTopology
import com.pico.spatial.core.ecs.resource.SphereOption
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 圣诞雪夜场景：雪地、雪松林、圣诞树（礼物 / 彩球 / 星星 / 串灯）、圣诞老人、雪人、飘雪。
 * 玩家站在原点，面朝 -Z，老虎围栏位于正前方。
 */
class ChristmasWorld {

    companion object {
        /** 玩家左前方的圣诞树位置（作为背景，不挡住正前方的老虎） */
        val TREE_POS = Vector3(-4.2f, 0f, -4.9f)

        /** 圣诞树高度：雪松模型本身高 1.0，缩放值即高度 */
        const val TREE_HEIGHT = 2.9f

        /** 老虎站位：整块地图中间的空地上（圆形地盘的正圆心） */
        val TIGER_POS = Vector3(0f, 0f, -3.4f)

        /** 木台台面高度（胸口高度，抬头就能看到老虎、伸手也够得着） */
        const val ARENA_TOP = 0.42f

        /** 老虎地盘：以圆心为中心的一大块圆形木台，半径 3.0（直径 6m） */
        const val ARENA_RADIUS = 3.0f
        const val ARENA_CENTER_X = 0f
        const val ARENA_CENTER_Z = -3.4f

        /** 眼睛离地面的距离：调小一点等于把场景整体抬高，站着摸老虎更顺手 */
        const val EYE_HEIGHT = 1.2f

        private const val TAG = "GongBaiwanWorld"
    }

    private var content: SpatialViewContent? = null
    private val detachables = mutableListOf<Entity>()

    /** 场景几何的总根节点：移动 / 转向时整体平移旋转它，玩家相当于在场景里走动 */
    private var sceneRoot: Entity? = null

    /** 固定景观（圣诞老人、雪人）的根节点：只跟第一次对齐，之后不再随移动变化 */
    private var staticRoot: Entity? = null

    /** 为 true 时 addMesh 建的物件挂到固定景观节点上 */
    private var staticMode = false
    private var rotY = 0f
    private var offset = Vector3(0f, 0f, 0f)

    /** 玩家脚底位置（来自头显位姿）、起始朝向 */
    private var playerFloor = Vector3(0f, 0f, 0f)
    private var playerYaw = 0f
    private var anchored = false

    /** 视野高度微调：整体上下挪场景，方便不同身高的人摸到老虎 */
    private var viewHeight = 0f

    /**
     * 玩家当前所在的场景内站位。
     * 默认站在老虎正前方 0.3m 的位置（而不是场景原点），站起来一伸手就能摸到虎头，
     * 不用先传送才够得着。
     */
    private var currentAnchor = Vector3(TIGER_POS.x, 0f, TIGER_POS.z + 1.40f)

    /** 老虎周围可传送的光点（位置是场景内坐标） */
    val anchors = mutableListOf<Anchor>()

    class Anchor(val position: Vector3, val orb: Entity)

    private val meshes = mutableListOf<MeshResource>()
    private val materials = mutableListOf<Material>()

    private lateinit var sphereMesh: MeshResource
    private lateinit var lowSphereMesh: MeshResource
    private lateinit var boxMesh: MeshResource
    private lateinit var coneMesh: MeshResource
    private lateinit var cylinderMesh: MeshResource

    private lateinit var snowMat: Material
    private lateinit var trunkMat: Material
    private lateinit var giftRedMat: Material
    private lateinit var giftGreenMat: Material
    private lateinit var giftGoldMat: Material
    private lateinit var ribbonMat: Material
    private lateinit var starMat: UnlitMaterial
    private lateinit var wreathMat: Material

    private val baubleMats = mutableListOf<UnlitMaterial>()
    private val stringLightMats = mutableListOf<UnlitMaterial>()
    private val snowFlakes = mutableListOf<SnowFlake>()
    private val twinkles = mutableListOf<Twinkle>()

    private var iceMat: Material? = null

    private var time = 0f

    private class SnowFlake(
        val entity: Entity,
        val x: Float,
        val z: Float,
        var y: Float,
        val speed: Float,
        val drift: Float,
        val phase: Float,
    )

    /** 会呼吸闪烁的灯珠 */
    private class Twinkle(
        val entity: Entity,
        val phase: Float,
        val base: Float,
    )

    fun attach(viewContent: SpatialViewContent) {
        content = viewContent
    }

    /** 模型与材质需要协程加载，在 SpatialView 的 initial 里调用 */
    suspend fun build() {
        val viewContent = content ?: return
        createResources()

        val root = Entity()
        root.setName("ChristmasWorldRoot")
        root.components.set(TransformComponent().apply { position = Vector3(0f, 0f, 0f) })
        viewContent.addEntity(root)
        sceneRoot = root

        // 固定景观（圣诞老人、雪人）挂在另一个根节点上：
        // 只跟随第一次对齐，之后玩家用手柄移动 / 转向时它们待在原地不动
        val scenery = Entity()
        scenery.setName("FixedSceneryRoot")
        scenery.components.set(TransformComponent().apply { position = Vector3(0f, 0f, 0f) })
        viewContent.addEntity(scenery)
        staticRoot = scenery

        buildLights(viewContent)
        buildGround(viewContent)
        buildPineForest(viewContent)
        buildChristmasTree(viewContent)
        buildGifts(viewContent)
        buildFestiveDecor(viewContent)
        buildSnowfall(viewContent)
    }

    /** 把实体挂到固定景观根节点（只跟第一次对齐，之后不随移动 / 转向变化） */
    private fun addStatic(entity: Entity) {
        val fixed = staticRoot
        if (fixed != null) fixed.addChild(entity) else addProp(entity)
    }

    /** 把实体挂到场景根节点（会跟着移动 / 转向一起走） */
    fun addProp(entity: Entity) {
        val root = sceneRoot
        if (root != null) root.addChild(entity) else content?.addEntity(entity)
    }

    // ---------------- 传送 ----------------

    /** 场景内坐标 → 玩家所在的世界坐标 */
    fun toWorld(stage: Vector3): Vector3 {
        val c = cos(rotY)
        val s = sin(rotY)
        return Vector3(
            stage.x * c + stage.z * s + offset.x,
            stage.y + offset.y,
            -stage.x * s + stage.z * c + offset.z,
        )
    }

    /** 世界坐标 → 场景内坐标（手上的肉要摆回场景里时用） */
    fun toStage(world: Vector3): Vector3 {
        val x = world.x - offset.x
        val y = world.y - offset.y
        val z = world.z - offset.z
        val c = cos(rotY)
        val s = sin(rotY)
        return Vector3(x * c - z * s, y, x * s + z * c)
    }

    /**
     * 传送到某个光点：整体平移 + 旋转场景，
     * 让玩家站在该点、老虎正好在正前方。
     */
    fun teleportTo(stageAnchor: Vector3) {
        currentAnchor = stageAnchor
        applyTransform()
    }

    /**
     * 以玩家真实头显位姿为基准摆放场景：
     * 玩家脚下就是场景原点，正前方就是场景的 -Z 方向。
     * 这样不管系统给的坐标系原点在哪，场景都会落在人脚下、朝着人看的方向。
     */
    fun anchorToPlayer(headPosition: Vector3, headYaw: Float): Boolean {
        // 头显没戴或还没定位时上报的高度接近 0，这种位姿不能用来对齐
        if (headPosition.y < 0.6f) return false

        // 场景地面摆到眼睛下方 EYE_HEIGHT 处，人正好站在场景里
        val floorY = headPosition.y - EYE_HEIGHT
        playerFloor = Vector3(headPosition.x, floorY, headPosition.z)
        playerYaw = headYaw
        if (!anchored) {
            anchored = true
            applyTransform()
            // 固定景观只跟这一次对齐，之后再移动 / 转向都不动
            staticRoot?.components?.get(TransformComponent::class.java)?.apply {
                eulerAngles = EulerAngles(0f, rotY * 57.29578f, 0f)
                position = offset
            }
            android.util.Log.i(
                TAG,
                "scene anchored to player: floor=$playerFloor yaw=$playerYaw",
            )
        }
        return true
    }

    /**
     * 玩家走远了就把整个场景平移回他面前：保持朝向不变，只挪位置。
     * 作用是不让人「走丢」到离老虎两三米外、怎么都摸不到。
     */
    fun recenterToPlayer(headPosition: Vector3, headYaw: Float): Boolean {
        if (!anchored || headPosition.y < 0.6f) return false
        playerFloor = Vector3(headPosition.x, headPosition.y - EYE_HEIGHT, headPosition.z)
        playerYaw = headYaw
        currentAnchor = Vector3(TIGER_POS.x, 0f, TIGER_POS.z + 1.40f)
        applyTransform()
        android.util.Log.i(TAG, "scene recentered to player: floor=$playerFloor yaw=$playerYaw")
        return true
    }

    private fun applyTransform() {
        val root = sceneRoot ?: return
        val anchor = currentAnchor
        val ux = TIGER_POS.x - anchor.x
        val uz = TIGER_POS.z - anchor.z
        // 让「光点 → 老虎」的方向对准玩家的正前方
        val alignYaw =
            if (ux * ux + uz * uz < 0.0001f) 0f
            else Math.atan2(-ux.toDouble(), uz.toDouble()).toFloat() + PI.toFloat()
        val theta = alignYaw + playerYaw
        rotY = theta

        val c = cos(theta)
        val s = sin(theta)
        val rx = anchor.x * c + anchor.z * s
        val rz = -anchor.x * s + anchor.z * c
        offset = Vector3(playerFloor.x - rx, playerFloor.y + viewHeight, playerFloor.z - rz)

        root.components[TransformComponent::class.java]?.apply {
            eulerAngles = EulerAngles(0f, theta * 57.29578f, 0f)
            position = offset
        }
    }

    /**
     * 视野高度微调：把整个场景上下挪一段距离。
     * 给人一个「升降台」，够不着老虎的时候可以把自己"抬"起来或者"降"下去。
     */
    fun adjustViewHeight(delta: Float) {
        viewHeight = (viewHeight + delta).coerceIn(-1.2f, 1.2f)
        // 只改高度，不要重算位置（否则会把玩家用手柄走出来的位移一起抹掉）
        offset = Vector3(offset.x, offset.y + delta, offset.z)
        applyRawTransform()
        android.util.Log.i(TAG, "view height adjusted: $viewHeight")
    }

    /** 手柄左摇杆：按世界坐标平移整个场景，相当于玩家自己在走 */
    fun movePlayer(dx: Float, dz: Float) {
        if (!anchored) return
        offset = Vector3(offset.x + dx, offset.y, offset.z + dz)
        applyRawTransform()
    }

    /**
     * 手柄右摇杆：绕玩家自身旋转整个场景，相当于转身。
     * 正角度 = 视角向右转，负角度 = 向左转。
     */
    fun turnPlayer(delta: Float) {
        if (!anchored) return
        rotY += delta
        val c = cos(delta)
        val s = sin(delta)
        val ox = offset.x - playerFloor.x
        val oz = offset.z - playerFloor.z
        offset = Vector3(
            playerFloor.x + ox * c + oz * s,
            offset.y,
            playerFloor.z - ox * s + oz * c,
        )
        applyRawTransform()
    }

    private fun applyRawTransform() {
        val root = sceneRoot ?: return
        root.components[TransformComponent::class.java]?.apply {
            eulerAngles = EulerAngles(0f, rotY * 57.29578f, 0f)
            position = offset
        }
    }

    private fun createResources() {
        sphereMesh = MeshResource.createSphere(1f).also { it.toGlobal(); meshes.add(it) }
        lowSphereMesh = MeshResource.createSphere(
            SphereOption(1f).setTopology(PrimitiveSphereTopology.ICOSAHEDRON)
        ).also { it.toGlobal(); meshes.add(it) }
        // 直角盒 12 面；圆角盒（cornerRadius > 0）会被细分成 8972 面，场景里盒子太多用不起
        boxMesh = MeshResource.createBox(Vector3(1f, 1f, 1f), 0f).also { it.toGlobal(); meshes.add(it) }
        coneMesh = MeshResource.createCone(1f, 1f).also { it.toGlobal(); meshes.add(it) }
        cylinderMesh = MeshResource.createCylinder(1f, 1f).also { it.toGlobal(); meshes.add(it) }

        snowMat = pbr(0.96f, 0.97f, 1f, roughness = 0.85f)
        trunkMat = pbr(0.32f, 0.2f, 0.13f, roughness = 0.9f)
        giftRedMat = pbr(0.78f, 0.1f, 0.13f, roughness = 0.45f)
        giftGreenMat = pbr(0.08f, 0.42f, 0.22f, roughness = 0.5f)
        giftGoldMat = pbr(0.85f, 0.62f, 0.16f, roughness = 0.28f, metallic = 0.65f)
        ribbonMat = pbr(0.95f, 0.93f, 0.88f, roughness = 0.35f)
        iceMat = pbr(0.72f, 0.86f, 0.95f, roughness = 0.2f)

        starMat = unlit(1f, 0.86f, 0.42f)
        wreathMat = pbr(0.07f, 0.3f, 0.14f, roughness = 0.85f)

        baubleMats.clear()
        baubleMats.add(unlit(0.9f, 0.15f, 0.18f))
        baubleMats.add(unlit(0.98f, 0.78f, 0.25f))
        baubleMats.add(unlit(0.2f, 0.55f, 0.95f))
        baubleMats.add(unlit(0.85f, 0.9f, 0.95f))

        stringLightMats.clear()
        stringLightMats.add(unlit(1f, 0.88f, 0.55f))
        stringLightMats.add(unlit(1f, 0.55f, 0.35f))
        stringLightMats.add(unlit(0.45f, 0.9f, 1f))
    }

    private fun pbr(
        r: Float,
        g: Float,
        b: Float,
        roughness: Float = 0.6f,
        metallic: Float = 0f,
    ): Material {
        val material = PhysicallyBasedMaterial.create(BlendingMode.OPAQUE)
        material.setBaseColor(Color4(r, g, b, 1f))
        material.setRoughness(roughness)
        material.setMetallic(metallic)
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

    // ---------------- 光照 ----------------

    private fun buildLights(viewContent: SpatialViewContent) {
        // 冷色月光，从左上后方打下来，给雪地一层蓝调
        val moon = Entity()
        moon.components.set(TransformComponent().apply {
            position = Vector3(-2f, 5f, 1.5f)
            eulerAngles = EulerAngles(52f, -28f, 0f)
        })
        moon.components.set(DirectionalLightComponent(Color4(0.62f, 0.74f, 1f, 1f), 1.15f, false))
        viewContent.addEntity(moon)
        detachables.add(moon)

        // 圣诞树的暖光
        addPointLight(viewContent, Vector3(TREE_POS.x, 1.5f, TREE_POS.z + 0.25f), Color4(1f, 0.72f, 0.36f, 1f), 4.5f, 5.5f)
        addPointLight(viewContent, Vector3(TIGER_POS.x - 0.6f, 1.1f, TIGER_POS.z + 1.1f), Color4(1f, 0.8f, 0.55f, 1f), 2.4f, 4.5f)
        // 老虎头顶的暖色补光，保证白色毛皮在雪地里也有明暗层次
        addPointLight(viewContent, Vector3(TIGER_POS.x, 2.3f, TIGER_POS.z + 1.0f), Color4(1f, 0.9f, 0.76f, 1f), 7f, 6f)
        // 场地整体的一层暖光，避免雪夜偏冷发灰
        addPointLight(viewContent, Vector3(TIGER_POS.x, 4.2f, TIGER_POS.z), Color4(1f, 0.82f, 0.62f, 1f), 8f, 12f)
        addPointLight(viewContent, Vector3(2.4f, 1.4f, -2.6f), Color4(0.8f, 0.88f, 1f, 1f), 1.8f, 4.5f)
    }

    private fun addPointLight(
        viewContent: SpatialViewContent,
        position: Vector3,
        color: Color4,
        intensity: Float,
        radius: Float,
    ) {
        val entity = Entity()
        entity.components.set(TransformComponent().apply { this.position = position })
        entity.components.set(PointLightComponent(color, intensity, radius))
        viewContent.addEntity(entity)
        detachables.add(entity)
    }

    // ---------------- 地面 ----------------

    private fun buildGround(viewContent: SpatialViewContent) {
        // 雪地：一整块厚雪板，铺得比可见范围更大，避免看到边缘露底
        addMesh(viewContent, boxMesh, snowMat, Vector3(0f, -0.14f, -1.6f), Vector3(40f, 0.3f, 40f))

        // 起伏的雪堆（半球压扁），让地面不是纯平的
        val random = Random(7)
        repeat(16) {
            val angle = random.nextFloat() * 2f * PI.toFloat()
            val dist = 4.2f + random.nextFloat() * 6.5f
            val x = cos(angle) * dist
            val z = sin(angle) * dist - 1.6f
            val radius = 0.9f + random.nextFloat() * 1.9f
            addMesh(
                viewContent, lowSphereMesh, snowMat,
                Vector3(x, -0.08f, z),
                Vector3(radius, 0.22f + random.nextFloat() * 0.18f, radius * 0.85f),
            )
        }

        // 中间留出一条通向老虎围栏的雪道，两侧各一盏小雪灯
        addMesh(viewContent, lowSphereMesh, snowMat, Vector3(-1.15f, 0.02f, -1.35f), Vector3(0.55f, 0.18f, 0.55f))
        addMesh(viewContent, lowSphereMesh, snowMat, Vector3(1.15f, 0.02f, -1.35f), Vector3(0.55f, 0.18f, 0.55f))

        // 老虎的场地：加高的深色木台，台面正好在胸口高度，
        // 老虎的地盘：一整块圆形木台（半径 3m），圆心就在地图中间
        val arenaCenterZ = ARENA_CENTER_Z
        addMesh(
            viewContent, cylinderMesh, trunkMat,
            Vector3(ARENA_CENTER_X, ARENA_TOP - 0.05f, arenaCenterZ),
            Vector3(ARENA_RADIUS, 0.1f, ARENA_RADIUS),
        )
        addMesh(
            viewContent, cylinderMesh, trunkMat,
            Vector3(ARENA_CENTER_X, 0.16f, arenaCenterZ),
            Vector3(ARENA_RADIUS - 0.12f, 0.32f, ARENA_RADIUS - 0.12f),
        )
        // 老虎脚下再垫一圈更亮的圆垫，衬托主体
        addMesh(
            viewContent, cylinderMesh, trunkMat,
            Vector3(TIGER_POS.x, ARENA_TOP + 0.005f, TIGER_POS.z),
            Vector3(1.5f, 0.02f, 1.5f),
        )
        // 沿圆周一圈矮木桩，围出圆形地盘的边界
        repeat(8) { index ->
            val angle = index / 8f * 2f * kotlin.math.PI.toFloat()
            addMesh(
                viewContent, boxMesh, trunkMat,
                Vector3(
                    ARENA_CENTER_X + kotlin.math.cos(angle) * (ARENA_RADIUS - 0.12f),
                    ARENA_TOP + 0.24f,
                    arenaCenterZ + kotlin.math.sin(angle) * (ARENA_RADIUS - 0.12f),
                ),
                Vector3(0.1f, 0.48f, 0.1f),
            )
        }
    }

    // ---------------- 雪松林 ----------------

    private suspend fun buildPineForest(viewContent: SpatialViewContent) {
        val pineTemplate = try {
            Entity.loadSuspend("asset://models/pine_snow.glb")
        } catch (t: Throwable) {
            null
        }

        // 环形雪松：刻意留出正前方视线走廊（|x| < 3 的位置不放树），不挡老虎
        // 雪松模型高 1.0、原点在中心，所以落地高度 = 0.5 * 缩放（之前按 1.0 放，树全悬空了）
        val ring = listOf(
            Triple(-4.9f, -2.6f, 1.7f),
            Triple(-6.4f, -5.2f, 2.2f),
            Triple(-3.7f, -6.4f, 1.9f),
            Triple(-1.4f, -7.9f, 2.4f),
            Triple(1.9f, -8.3f, 2.1f),
            Triple(4.2f, -6.6f, 2.0f),
            Triple(6.1f, -4.4f, 2.4f),
            Triple(6.9f, -1.6f, 2.0f),
            Triple(6.2f, 1.4f, 1.8f),
            Triple(3.8f, 2.9f, 2.0f),
            Triple(-4.1f, 2.2f, 1.7f),
            Triple(-6.7f, 0.4f, 2.1f),
        )
        if (pineTemplate != null) {
            ring.forEachIndexed { index, (x, z, scale) ->
                val clone = pineTemplate.clone() ?: return@forEachIndexed
                clone.components[TransformComponent::class.java]?.apply {
                    setPosition(Vector3(x, 0.5f * scale, z))
                    setEulerAngles(EulerAngles(0f, index * 47f, 0f))
                    setScaleVector(Vector3(scale, scale, scale))
                }
                addProp(clone)
                detachables.add(clone)
            }
        }

        // 素材库里的雪堆模型，贴在围栏边上
        val moundTemplate = try {
            Entity.loadSuspend("asset://models/snow_mound.glb")
        } catch (t: Throwable) {
            null
        }
        moundTemplate?.let { template ->
            // 雪堆模型高 0.38（Y ±0.19），y 按「半高 × 缩放」压进雪地里
            listOf(
                Triple(-1.9f, 1.1f, -2.6f),
                Triple(1.95f, 0.95f, -2.5f),
                Triple(-2.9f, 1.2f, -1.2f),
                Triple(2.85f, 1.0f, -1.3f),
            ).forEach { (x, scale, z) ->
                val clone = template.clone() ?: return@forEach
                clone.components[TransformComponent::class.java]?.apply {
                    setPosition(Vector3(x, 0.1f * scale, z))
                    setScaleVector(Vector3(scale, scale * 0.7f, scale))
                }
                addProp(clone)
                detachables.add(clone)
            }
        }
    }

    // ---------------- 圣诞树 ----------------

    private suspend fun buildChristmasTree(viewContent: SpatialViewContent) {
        val treeBase = TREE_POS
        // 雪松模型高 1.0、半宽 0.38、原点在中心：缩放就是目标高度，落地高度 = 高度 / 2
        val treeScale = TREE_HEIGHT
        val treeRadius = 0.38f * treeScale * 0.95f

        // 树干
        addMesh(
            viewContent, cylinderMesh, trunkMat,
            Vector3(treeBase.x, 0.3f, treeBase.z),
            Vector3(0.14f, 0.66f, 0.14f),
        )

        val pine = try {
            Entity.loadSuspend("asset://models/pine_snow.glb")
        } catch (t: Throwable) {
            null
        }
        if (pine != null) {
            val clone = pine.clone()
            clone?.components?.get(TransformComponent::class.java)?.apply {
                setPosition(Vector3(treeBase.x, 0.5f * treeScale, treeBase.z))
                setEulerAngles(EulerAngles(0f, 18f, 0f))
                setScaleVector(Vector3(treeRadius / 0.38f, treeScale, treeRadius / 0.38f))
            }
            clone?.let {
                addProp(it)
                detachables.add(it)
            }
        } else {
            // 兜底：三层圆锥
            repeat(3) { i ->
                val r = treeRadius * (1f - i * 0.26f)
                addMesh(
                    viewContent, coneMesh, pbr(0.09f, 0.36f, 0.2f, roughness = 0.8f),
                    Vector3(treeBase.x, 0.95f + i * 0.7f, treeBase.z),
                    Vector3(r, 1.0f, r),
                )
            }
        }

        // 彩球：绕树螺旋分布，半径跟着树冠的锥面走
        val random = Random(21)
        repeat(26) { index ->
            val t = index / 26f
            val angle = t * 2f * PI.toFloat() * 2.4f
            val y = 0.45f + t * (TREE_HEIGHT - 0.8f)
            val radius = treeRadius * (1f - y / TREE_HEIGHT) * 0.95f
            val s = 0.05f + random.nextFloat() * 0.03f
            addMesh(
                viewContent, lowSphereMesh, baubleMats[index % baubleMats.size],
                Vector3(
                    treeBase.x + cos(angle) * radius,
                    y,
                    treeBase.z + sin(angle) * radius,
                ),
                Vector3(s, s, s),
            )
        }

        // 串灯：细小的发光点，呈螺旋缠绕，逐颗呼吸闪烁
        repeat(56) { index ->
            val t = index / 56f
            val angle = t * 2f * PI.toFloat() * 3.2f + 0.6f
            val y = 0.5f + t * (TREE_HEIGHT - 0.75f)
            val radius = treeRadius * (1f - y / TREE_HEIGHT) * 1.0f
            addGlow(
                viewContent, boxMesh, stringLightMats[index % stringLightMats.size],
                Vector3(
                    treeBase.x + cos(angle) * radius,
                    y,
                    treeBase.z + sin(angle) * radius,
                ),
                0.032f, index * 0.45f,
            )
        }

        // 树顶星星：两片交叉的菱形 + 一圈光
        val starY = TREE_HEIGHT + 0.14f
        for (i in 0 until 2) {
            addMesh(
                viewContent, boxMesh, starMat,
                Vector3(treeBase.x, starY, treeBase.z),
                Vector3(0.2f, 0.2f, 0.2f),
                EulerAngles(0f, i * 45f, 45f),
            )
        }
        addMesh(
            viewContent, lowSphereMesh, starMat,
            Vector3(treeBase.x, starY, treeBase.z),
            Vector3(0.1f, 0.1f, 0.1f),
        )
    }

    // ---------------- 礼物盒 ----------------

    private fun buildGifts(viewContent: SpatialViewContent) {
        val gifts = listOf(
            // x, y, z, size, yaw, material
            floatArrayOf(TREE_POS.x - 0.95f, 0.16f, TREE_POS.z + 0.55f, 0.34f, 22f, 0f),
            floatArrayOf(TREE_POS.x - 0.45f, 0.14f, TREE_POS.z + 0.95f, 0.28f, -14f, 1f),
            floatArrayOf(TREE_POS.x + 0.35f, 0.17f, TREE_POS.z + 0.75f, 0.36f, 8f, 2f),
            floatArrayOf(TREE_POS.x + 0.85f, 0.12f, TREE_POS.z + 0.35f, 0.24f, -30f, 1f),
            floatArrayOf(TREE_POS.x - 0.2f, 0.34f, TREE_POS.z + 0.62f, 0.2f, 40f, 0f),
        )
        val mats = listOf(giftRedMat, giftGreenMat, giftGoldMat)
        gifts.forEachIndexed { index, gift ->
            val size = gift[3]
            val pos = Vector3(gift[0], gift[1], gift[2])
            val yaw = gift[4]
            val material = mats[gift[5].toInt() % mats.size]
            addMesh(viewContent, boxMesh, material, pos, Vector3(size, size, size), EulerAngles(0f, yaw, 0f))
            // 十字缎带
            addMesh(
                viewContent, boxMesh, ribbonMat,
                Vector3(pos.x, pos.y, pos.z),
                Vector3(size * 1.02f, size * 1.02f, size * 0.16f),
                EulerAngles(0f, yaw, 0f),
            )
            addMesh(
                viewContent, boxMesh, ribbonMat,
                Vector3(pos.x, pos.y, pos.z),
                Vector3(size * 0.16f, size * 1.02f, size * 1.02f),
                EulerAngles(0f, yaw, 0f),
            )
            // 蝴蝶结
            addMesh(
                viewContent, lowSphereMesh, ribbonMat,
                Vector3(pos.x, pos.y + size * 0.55f, pos.z),
                Vector3(size * 0.3f, size * 0.16f, size * 0.3f),
                EulerAngles(0f, yaw + index * 15f, 0f),
            )
        }
    }

    // ---------------- 圣诞老人 & 雪人 ----------------

    // ---------------- 节日装饰 ----------------

    /** 灯柱、灯带、花环、糖果拐杖、散落的礼物，让场景有点圣诞夜的热闹劲 */
    private fun buildFestiveDecor(viewContent: SpatialViewContent) {
        val arenaCenterZ = ARENA_CENTER_Z

        // 木台四周的灯带：贴着台面边缘跑一圈，交替暖金 / 红 / 冰蓝，会呼吸闪烁
        val edgeLights = 44
        val ringRadius = ARENA_RADIUS - 0.08f
        for (i in 0 until edgeLights) {
            val angle = i / edgeLights.toFloat() * 2f * kotlin.math.PI.toFloat()
            addGlow(
                viewContent, boxMesh, stringLightMats[i % stringLightMats.size],
                Vector3(
                    ARENA_CENTER_X + kotlin.math.cos(angle) * ringRadius,
                    ARENA_TOP + 0.05f,
                    arenaCenterZ + kotlin.math.sin(angle) * ringRadius,
                ),
                0.055f, i * 0.55f,
            )
        }

        // 地盘外圈四根灯柱：木柱 + 顶端暖光球
        repeat(4) { index ->
            val angle = (index / 4f + 0.125f) * 2f * kotlin.math.PI.toFloat()
            val x = ARENA_CENTER_X + kotlin.math.cos(angle) * (ARENA_RADIUS + 0.35f)
            val z = arenaCenterZ + kotlin.math.sin(angle) * (ARENA_RADIUS + 0.35f)
            addMesh(viewContent, cylinderMesh, trunkMat, Vector3(x, 0.45f, z), Vector3(0.06f, 0.9f, 0.06f))
            addGlow(
                viewContent, lowSphereMesh, stringLightMats[index % stringLightMats.size],
                Vector3(x, 1.0f, z), 0.1f, index * 1.4f,
            )
        }

        // 场地前沿两根糖果拐杖
        addCandyCane(viewContent, -1.2f, TIGER_POS.z + 0.6f)
        addCandyCane(viewContent, 1.2f, TIGER_POS.z + 0.6f)

        // 前沿两根木桩上挂花环
        addWreath(viewContent, -2.0f, 0.56f, arenaCenterZ + ARENA_RADIUS - 0.45f)
        addWreath(viewContent, 2.0f, 0.56f, arenaCenterZ + ARENA_RADIUS - 0.45f)

        // 台面上再散几个礼物盒
        val giftMats = listOf(giftRedMat, giftGreenMat, giftGoldMat)
        listOf(
            floatArrayOf(-1.6f, 0.16f, -2.9f, 0.3f, 24f, 0f),
            floatArrayOf(1.7f, 0.14f, -2.8f, 0.26f, -18f, 1f),
            floatArrayOf(-0.95f, 0.12f, -3.15f, 0.22f, 40f, 2f),
        ).forEach { g ->
            val size = g[3]
            val pos = Vector3(g[0], g[1], g[2])
            val yaw = EulerAngles(0f, g[4], 0f)
            addMesh(viewContent, boxMesh, giftMats[g[5].toInt() % giftMats.size], pos, Vector3(size, size, size), yaw)
            addMesh(viewContent, boxMesh, ribbonMat, pos, Vector3(size * 1.02f, size * 1.02f, size * 0.16f), yaw)
        }
    }

    /** 会呼吸闪烁的灯珠（预算是直角盒 12 面，几十颗也不心疼） */
    private fun addGlow(
        viewContent: SpatialViewContent,
        mesh: MeshResource,
        material: Material,
        position: Vector3,
        size: Float,
        phase: Float,
    ) {
        val entity = addMesh(viewContent, mesh, material, position, Vector3(size, size, size))
        twinkles.add(Twinkle(entity, phase, size))
    }

    /** 白杆红纹的糖果拐杖 */
    private fun addCandyCane(viewContent: SpatialViewContent, x: Float, z: Float) {
        addMesh(viewContent, cylinderMesh, ribbonMat, Vector3(x, 0.45f, z), Vector3(0.045f, 0.9f, 0.045f))
        repeat(3) { i ->
            addMesh(
                viewContent, cylinderMesh, giftRedMat,
                Vector3(x, 0.18f + i * 0.26f, z), Vector3(0.05f, 0.07f, 0.05f),
            )
        }
        // 顶端的弯钩
        addMesh(viewContent, lowSphereMesh, ribbonMat, Vector3(x + 0.08f, 0.9f, z), Vector3(0.09f, 0.055f, 0.055f))
    }

    /** 冬青花环：一圈墨绿 + 几颗红果 */
    private fun addWreath(viewContent: SpatialViewContent, cx: Float, cy: Float, cz: Float) {
        val radius = 0.2f
        for (i in 0 until 10) {
            val a = i / 10f * 2f * PI.toFloat()
            addMesh(
                viewContent, boxMesh, wreathMat,
                Vector3(cx + cos(a) * radius, cy + sin(a) * radius, cz),
                Vector3(0.07f, 0.07f, 0.045f),
                EulerAngles(0f, 0f, a * 57.2958f),
            )
        }
        for (i in 0 until 4) {
            val a = i / 4f * 2f * PI.toFloat() + 0.4f
            addMesh(
                viewContent, boxMesh, giftRedMat,
                Vector3(cx + cos(a) * radius, cy + sin(a) * radius, cz + 0.03f),
                Vector3(0.035f, 0.035f, 0.035f),
            )
        }
    }

    // ---------------- 传送光点 ----------------

    /**
     * 老虎周围 5 个可传送光点：对着光点捏合，玩家会「瞬移」过去，
     * 视角由 [teleportTo] 自动转到正对老虎。
     */
    private fun buildTeleportAnchors(viewContent: SpatialViewContent) {
        val glowMat = unlit(1f, 0.86f, 0.5f)
        val padMat = unlit(0.22f, 0.3f, 0.26f)
        // 围绕老虎的 5 个站位：正前方对着虎头，左右前方靠近头部，左右两侧贴着身体
        val spots = listOf(
            Vector3(0f, 0f, -0.30f),
            Vector3(-0.78f, 0f, -0.55f),
            Vector3(0.78f, 0f, -0.55f),
            Vector3(-1.05f, 0f, -1.55f),
            Vector3(1.05f, 0f, -1.55f),
        )
        spots.forEach { spot ->
            // 地面发光圆盘
            addMesh(viewContent, cylinderMesh, padMat, Vector3(spot.x, 0.11f, spot.z), Vector3(0.22f, 0.03f, 0.22f))
            // 竖直光柱，远处也能看见
            addMesh(
                viewContent, cylinderMesh, glowMat,
                Vector3(spot.x, 0.34f, spot.z), Vector3(0.022f, 0.42f, 0.022f),
            )
            // 悬浮光球
            val orb = addMesh(
                viewContent, lowSphereMesh, glowMat,
                Vector3(spot.x, 0.58f, spot.z), Vector3(0.14f, 0.14f, 0.14f),
            )
            anchors.add(Anchor(spot, orb))
        }
    }

    // ---------------- 飘雪 ----------------

    private fun buildSnowfall(viewContent: SpatialViewContent) {
        val snowMatLocal = unlit(0.98f, 0.99f, 1f)
        val random = Random(99)
        repeat(140) {
            val angle = random.nextFloat() * 2f * PI.toFloat()
            val dist = random.nextFloat() * 7.5f
            val entity = addMesh(
                viewContent, boxMesh, snowMatLocal,
                Vector3(cos(angle) * dist, random.nextFloat() * 5f, sin(angle) * dist - 1.6f),
                Vector3(0.022f, 0.022f, 0.022f),
            )
            snowFlakes.add(
                SnowFlake(
                    entity = entity,
                    x = cos(angle) * dist,
                    z = sin(angle) * dist - 1.6f,
                    y = random.nextFloat() * 5f,
                    speed = 0.28f + random.nextFloat() * 0.42f,
                    drift = 0.25f + random.nextFloat() * 0.35f,
                    phase = random.nextFloat() * 6.28f,
                )
            )
        }
    }

    // ---------------- 每帧更新 ----------------

    fun update(dt: Float) {
        time += dt
        // 灯珠呼吸闪烁
        for (twinkle in twinkles) {
            val k = 0.8f + 0.2f * sin(time * 2.6f + twinkle.phase)
            val s = twinkle.base * k
            twinkle.entity.components[TransformComponent::class.java]?.setScaleVector(Vector3(s, s, s))
        }
        for (flake in snowFlakes) {
            flake.y -= flake.speed * dt
            if (flake.y < 0.02f) flake.y = 4.6f
            val sway = sin(time * flake.drift + flake.phase) * 0.18f
            flake.entity.components[TransformComponent::class.java]?.setPosition(
                Vector3(flake.x + sway, flake.y, flake.z)
            )
        }
    }

    // ---------------- 工具 ----------------

    private fun addMesh(
        viewContent: SpatialViewContent,
        mesh: MeshResource,
        material: Material,
        position: Vector3,
        scale: Vector3,
        eulerAngles: EulerAngles = EulerAngles(0f, 0f, 0f),
    ): Entity {
        val entity = Entity()
        entity.components.set(TransformComponent().apply {
            this.position = position
            scaleVector = scale
            this.eulerAngles = eulerAngles
        })
        entity.components.set(ModelComponent(mesh, material))
        if (staticMode) {
            val fixed = staticRoot
            if (fixed != null) fixed.addChild(entity) else addProp(entity)
        } else {
            addProp(entity)
        }
        detachables.add(entity)
        return entity
    }

    fun dispose() {
        for (entity in detachables) {
            runCatching { entity.destroy() }
        }
        detachables.clear()
        snowFlakes.clear()
        twinkles.clear()
        for (material in materials) runCatching { material.close() }
        materials.clear()
        for (mesh in meshes) runCatching { mesh.close() }
        meshes.clear()
        content = null
    }
}
