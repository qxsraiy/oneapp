package com.oneapp.widget

import android.app.Application
import com.oneapp.widget.data.PreferencesManager

class OnePanelApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 预热单例，避免小部件进程首次渲染时初始化开销
        PreferencesManager.getInstance(this)
    }
}
