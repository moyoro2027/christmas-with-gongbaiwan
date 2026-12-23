package com.example.gongbaiwan.platform

import android.app.Application
import android.content.Context
import com.example.gongbaiwan.mainApp
import com.pico.spatial.ui.foundation.dsl.launch

/** 全局持有的 application context，音频等模块需要 */
object AppContextHolder {
    var context: Context? = null
        private set

    fun attach(context: Context) {
        this.context = context
    }
}

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppContextHolder.attach(this)
        launch(::mainApp)
    }
}
