package com.example.gongbaiwan.interaction

import android.util.Log
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hmd.HMDTrackingData
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlin.math.atan2

/**
 * 头显位姿：启动时用来把整个场景摆到玩家脚下、正对玩家的朝向，
 * 避免出现「场景飘在上方/下方、人站在场景外」的问题。
 */
class HeadTracker {

    private val provider = HMDTrackingProvider()

    var position: Vector3? = null
        private set

    /** 玩家朝向（绕 Y 的弧度），0 表示朝 -Z */
    var yaw = 0f
        private set

    var isTracking = false
        private set

    private var loggedOnce = false

    private val listener = object : DataProvider.DataListener<HMDTrackingData> {
        override fun onProvideData(data: HMDTrackingData) {
            val pose = data.hmdPose ?: return
            position = pose.position
            val forward = pose.rotation?.rotateVector(FORWARD)
            if (forward != null) {
                yaw = atan2(-forward.x, -forward.z)
            }
            isTracking = true
            if (!loggedOnce) {
                loggedOnce = true
                Log.i(TAG, "hmd pose: pos=$position yaw=$yaw")
            }
        }
    }

    fun start() {
        runCatching {
            provider.start()
            provider.addListener(listener)
            Log.i(TAG, "hmd provider started, support=${provider.supportState}")
        }.onFailure {
            Log.w(TAG, "hmd start failed", it)
        }
    }

    fun stop() {
        runCatching {
            provider.removeListener(listener)
            provider.stop()
        }
    }

    companion object {
        private const val TAG = "GongBaiwanHead"
        private val FORWARD = Vector3(0f, 0f, -1f)
    }
}
