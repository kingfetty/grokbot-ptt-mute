package com.kingfetty.grokptt

import android.app.Application

class GrokPttApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PttPrefs.init(this)
        PowerKeyMonitor.init(this)
    }
}
