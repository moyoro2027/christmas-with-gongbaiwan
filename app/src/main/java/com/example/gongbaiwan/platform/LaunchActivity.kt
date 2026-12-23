package com.example.gongbaiwan.platform

import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

/**
 * 入口 Activity。
 *
 * 手部追踪在 PICO 上是危险权限（com.picovr.permission.HAND_TRACKING），
 * 不申请的话 HandTrackingProvider 的 supportState 会一直是 WITHOUT_PERMISSION，
 * 手部数据永远不会来，摸老虎 / 抓肉全都没反应。所以进界面第一件事就是申请权限。
 */
class LaunchActivity : SpatialLaunchActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestTrackingPermissions()
    }

    private fun requestTrackingPermissions() {
        val missing = TRACKING_PERMISSIONS.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            Log.i(TAG, "tracking permissions already granted")
            return
        }
        Log.i(TAG, "requesting tracking permissions: $missing")
        runCatching {
            requestPermissions(missing.toTypedArray(), REQUEST_CODE)
        }.onFailure {
            Log.w(TAG, "requestPermissions failed", it)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CODE) return
        permissions.forEachIndexed { index, permission ->
            val granted = grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED
            Log.i(TAG, "permission $permission granted=$granted")
        }
    }

    companion object {
        private const val TAG = "GongBaiwan"
        private const val REQUEST_CODE = 1001
        private val TRACKING_PERMISSIONS = arrayOf(
            "com.picovr.permission.HAND_TRACKING",
        )
    }
}
