package com.example.gongbaiwan.interaction

import android.util.Log
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.controller.ControllerActionData
import com.pico.spatial.tracking.controller.ControllerTrackingData
import com.pico.spatial.tracking.controller.ControllerTrackingProvider

/**
 * 手柄追踪：把左右手柄的位置、朝向和扳机/握把值暴露出来。
 * 手柄和手势走同一套交互逻辑，用扳机代替捏合，用手柄指向代替手掌指向。
 */
class ControllerTracker {

    private val provider = ControllerTrackingProvider()

    var isTracking = false
        private set

    var rightPos: Vector3? = null
        private set
    var leftPos: Vector3? = null
        private set
    var rightForward: Vector3? = null
        private set
    var leftForward: Vector3? = null
        private set
    var rightTrigger = 0f
        private set
    var leftTrigger = 0f
        private set
    var rightGrip = 0f

    /** 左摇杆（x 右正 / y 上正）：控制前后左右移动 */
    var leftStickX = 0f
        private set
    var leftStickY = 0f
        private set

    /** 右摇杆（x 右正 / y 上正）：x 控制转向，左拨 = 向左转 */
    var rightStickX = 0f
        private set
    var rightStickY = 0f
        private set

    private var lastActionMs = 0L
        private set

    private var loggedOnce = false

    private val poseListener = object : DataProvider.DataListener<ControllerTrackingData> {
        override fun onProvideData(data: ControllerTrackingData) {
            val right = data.right
            val left = data.left
            // 没连手柄时固件会回 (0,0,0)，当成有手柄会凭空冒出一只「原点手」，这里过滤掉
            rightPos = right?.position?.takeIf { it.length() > 0.01f }
            leftPos = left?.position?.takeIf { it.length() > 0.01f }
            rightForward = if (rightPos != null) right?.rotation?.rotateVector(FORWARD) else null
            leftForward = if (leftPos != null) left?.rotation?.rotateVector(FORWARD) else null
            isTracking = rightPos != null || leftPos != null

            if (!loggedOnce && isTracking) {
                loggedOnce = true
                Log.i(TAG, "controller online: right=$rightPos forward=$rightForward")
            }
        }
    }

    private val actionListener = object : ControllerTrackingProvider.ControllerActionListener {
        override fun onControllerAction(actions: ControllerActionData) {
            lastActionMs = System.currentTimeMillis()
            rightTrigger = actions.right?.triggerValue ?: 0f
            leftTrigger = actions.left?.triggerValue ?: 0f
            rightGrip = actions.right?.gripValue ?: 0f
            leftStickX = actions.left?.thumbstickValue?.x ?: 0f
            leftStickY = actions.left?.thumbstickValue?.y ?: 0f
            rightStickX = actions.right?.thumbstickValue?.x ?: 0f
            rightStickY = actions.right?.thumbstickValue?.y ?: 0f
        }
    }

    /** 摇杆数据是否新鲜（手柄断连后不要留下一直在推的假数据） */
    val isStickFresh: Boolean
        get() = lastActionMs > 0L && System.currentTimeMillis() - lastActionMs < 600L

    fun start() {
        runCatching {
            provider.start()
            provider.addListener(poseListener)
            provider.addControllerActionListener(actionListener)
            Log.i(TAG, "controller provider started, support=${provider.supportState}")
        }.onFailure {
            Log.w(TAG, "controller start failed", it)
        }
    }

    fun stop() {
        runCatching {
            provider.removeListener(poseListener)
            provider.removeControllerActionListener(actionListener)
            provider.stop()
        }
    }

    /** 手柄射线：起点 + 单位朝向 */
    fun ray(): Pair<Vector3, Vector3>? {
        val pos = rightPos ?: leftPos ?: return null
        val forward = rightForward ?: leftForward ?: return null
        return pos to forward
    }

    /** 把手柄当成「手」：往朝向方向挪 8cm，模拟手心位置 */
    fun handPoint(): Vector3? {
        val (pos, forward) = ray() ?: return null
        return Vector3(
            pos.x + forward.x * 0.08f,
            pos.y + forward.y * 0.08f,
            pos.z + forward.z * 0.08f,
        )
    }

    /** 扳机按到一半以上，等同于手势捏合 */
    val triggerActive: Boolean
        get() = maxOf(rightTrigger, leftTrigger) > 0.6f

    companion object {
        private const val TAG = "GongBaiwanPad"
        private val FORWARD = Vector3(0f, 0f, -1f)
    }
}
