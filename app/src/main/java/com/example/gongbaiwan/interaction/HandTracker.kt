package com.example.gongbaiwan.interaction

import android.util.Log
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.hand.HandTrackingData
import com.pico.spatial.tracking.hand.HandTrackingProvider
import kotlin.math.sqrt

/**
 * 手部追踪数据：掌心、指尖、捏合值、以及系统给的「指向射线」。
 *
 * 注意：provider 停止回调时这里缓存的坐标会一直是最后一份，
 * 所以每个数据都带时间戳，超过 [STALE_MS] 没更新就当没有手，避免拿着过期坐标做判定。
 */
class HandTracker {

    private val provider = HandTrackingProvider()

    var isTracking = false
        private set

    var leftPalm: Vector3? = null
        private set
    var rightPalm: Vector3? = null
        private set
    var leftTip: Vector3? = null
        private set
    var rightTip: Vector3? = null
        private set
    var leftPinch = 0f
        private set
    var rightPinch = 0f
        private set

    /** 系统给的手部指向射线（比「掌心→指尖」稳） */
    var leftAimPos: Vector3? = null
        private set
    var rightAimPos: Vector3? = null
        private set
    var leftAimDir: Vector3? = null
        private set
    var rightAimDir: Vector3? = null
        private set

    /** 任一只手的手指位置（抚摸用，优先用指尖，其次掌心） */
    var leftHandPoint: Vector3? = null
        private set
    var rightHandPoint: Vector3? = null
        private set

    /** 捏合抓握点：拇指尖与食指尖的中点，抓肉时肉就握在这个点上 */
    var leftGripPoint: Vector3? = null
        private set
    var rightGripPoint: Vector3? = null
        private set

    private var lastUpdateMs = 0L
    private var loggedOnce = false
    private var diagFrames = 0

    /** 数据是不是新鲜的（小于 400ms 没更新说明追踪已经断了） */
    val isFresh: Boolean
        get() = isTracking && System.currentTimeMillis() - lastUpdateMs < STALE_MS

    private val listener = object : DataProvider.DataListener<HandTrackingData> {
        override fun onProvideData(data: HandTrackingData) {
            lastUpdateMs = System.currentTimeMillis()

            val left = data.left
            val right = data.right

            leftPalm = left?.palm()?.takeIf { it.isUsable() }
            rightPalm = right?.palm()?.takeIf { it.isUsable() }
            leftTip = left?.tip()?.takeIf { it.isUsable() }
            rightTip = right?.tip()?.takeIf { it.isUsable() }
            leftHandPoint = leftTip ?: leftPalm
            rightHandPoint = rightTip ?: rightPalm
            leftGripPoint = left?.gripPoint()?.takeIf { it.isUsable() } ?: leftHandPoint
            rightGripPoint = right?.gripPoint()?.takeIf { it.isUsable() } ?: rightHandPoint

            // pinch 只在 isReady 时才可信，否则固件会回一个假的常值（0.7），
            // 会让「没手的时候也一直在抓肉」
            leftPinch = data.leftPinch?.takeIf { it.isReady }?.pinchValue ?: 0f
            rightPinch = data.rightPinch?.takeIf { it.isReady }?.pinchValue ?: 0f

            val leftAim = data.leftAim?.takeIf { it.isReady }?.aimPose
            val rightAim = data.rightAim?.takeIf { it.isReady }?.aimPose
            leftAimPos = leftAim?.position?.takeIf { it.isUsable() }
            rightAimPos = rightAim?.position?.takeIf { it.isUsable() }
            leftAimDir = leftAim?.rotation?.rotateVector(FORWARD)
            rightAimDir = rightAim?.rotation?.rotateVector(FORWARD)

            isTracking = leftHandPoint != null || rightHandPoint != null ||
                leftAimPos != null || rightAimPos != null

            if (!loggedOnce && isTracking) {
                loggedOnce = true
                Log.i(
                    TAG,
                    "hand tracking online: leftPalm=$leftPalm rightPalm=$rightPalm " +
                        "aim=$rightAimPos pinch=$rightPinch"
                )
            }

            // 每 3 秒报一次原始数据，方便判断「有捏合但没关节」这类情况
            diagFrames += 1
            if (diagFrames >= 180) {
                diagFrames = 0
                Log.i(
                    TAG,
                    "hand diag: leftJoints=${left?.handJoints?.size ?: 0} " +
                        "rightJoints=${right?.handJoints?.size ?: 0} " +
                        "leftHome=$leftHandPoint rightHome=$rightHandPoint " +
                        "pinch=${leftPinch}/${rightPinch} " +
                        "aim=${leftAimPos != null}/${rightAimPos != null}",
                )
            }
        }
    }

    /**
     * 掌心：优先 PALM，其次 WRIST，最后退化成所有关节的平均点。
     * 直接用 joint(PALM) 在某些固件上会抛异常，所以这里全部用列表扫。
     */
    private fun HandPose.palm(): Vector3? {
        val joints = handJoints
        if (joints.isEmpty()) return null
        joints.firstOrNull { it.index == HandJoint.Index.PALM }?.let { return it.position }
        joints.firstOrNull { it.index == HandJoint.Index.WRIST }?.let { return it.position }
        return average(joints.map { it.position })
    }

    /** 指尖：优先食指，其次中指，都没有就取离掌心最远的那个关节 */
    private fun HandPose.tip(): Vector3? {
        val joints = handJoints
        if (joints.isEmpty()) return null
        joints.firstOrNull { it.index == HandJoint.Index.INDEX_TIP }?.let { return it.position }
        joints.firstOrNull { it.index == HandJoint.Index.MIDDLE_TIP }?.let { return it.position }
        val center = palm() ?: return null
        return joints.maxByOrNull { center.distanceTo(it.position) }?.position
    }

    /**
     * 抓握点：拇指尖与食指尖的中点，也就是捏合时两指捏住东西的位置。
     * 缺关节时退化成食指尖 / 拇指尖，再没有就返回 null 由上层用掌心兜底。
     */
    private fun HandPose.gripPoint(): Vector3? {
        val joints = handJoints
        if (joints.isEmpty()) return null
        val thumb = joints.firstOrNull { it.index == HandJoint.Index.THUMB_TIP }?.position
        val index = joints.firstOrNull { it.index == HandJoint.Index.INDEX_TIP }?.position
        return when {
            thumb != null && index != null -> Vector3(
                (thumb.x + index.x) * 0.5f,
                (thumb.y + index.y) * 0.5f,
                (thumb.z + index.z) * 0.5f,
            )
            index != null -> index
            thumb != null -> thumb
            else -> null
        }
    }

    private fun average(points: List<Vector3>): Vector3 {        if (points.isEmpty()) return Vector3(0f, 0f, 0f)
        var x = 0f
        var y = 0f
        var z = 0f
        for (point in points) {
            x += point.x
            y += point.y
            z += point.z
        }
        val n = points.size.toFloat()
        return Vector3(x / n, y / n, z / n)
    }

    fun start() {
        runCatching {
            provider.start()
            provider.addListener(listener)
            Log.i(TAG, "hand tracking provider started, support=${provider.supportState}")
        }.onFailure {
            Log.w(TAG, "hand tracking start failed", it)
        }
    }

    fun stop() {
        runCatching {
            provider.removeListener(listener)
            provider.stop()
        }
        clear()
    }

    private fun clear() {
        leftPalm = null
        rightPalm = null
        leftTip = null
        rightTip = null
        leftHandPoint = null
        rightHandPoint = null
        leftGripPoint = null
        rightGripPoint = null
        leftAimPos = null
        rightAimPos = null
        leftAimDir = null
        rightAimDir = null
        isTracking = false
    }

    /** 离目标最近的那只手的取点（数据过期时返回 null） */
    fun nearestHandPoint(target: Vector3): Vector3? {
        if (!isFresh) return null
        val left = leftHandPoint
        val right = rightHandPoint
        if (left == null) return right
        if (right == null) return left
        return if (left.distanceTo(target) <= right.distanceTo(target)) left else right
    }

    /** 手部指向射线：优先用系统给的 aim，没有就用掌心→指尖 */
    fun aimRay(): Pair<Vector3, Vector3>? {
        if (!isFresh) return null
        val aimPos = rightAimPos ?: leftAimPos
        val aimDir = rightAimDir ?: leftAimDir
        if (aimPos != null && aimDir != null) return Pair(aimPos, aimDir)

        val palm = rightPalm ?: leftPalm ?: return null
        val tip = rightTip ?: leftTip ?: return null
        val dx = tip.x - palm.x
        val dy = tip.y - palm.y
        val dz = tip.z - palm.z
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 0.0001f) return null
        return Pair(palm, Vector3(dx / len, dy / len, dz / len))
    }

    companion object {
        private const val TAG = "GongBaiwanHand"
        private const val STALE_MS = 400L
        private val FORWARD = Vector3(0f, 0f, -1f)

        /** 没在追踪的那只手固件会回 (0,0,0)，这种坐标不能当真实手位置用 */
        private fun Vector3.isUsable(): Boolean = x * x + y * y + z * z > 0.0004f

        fun Vector3.distanceTo(other: Vector3): Float {
            val dx = x - other.x
            val dy = y - other.y
            val dz = z - other.z
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
    }
}
