package edu.aub.helpagent

import android.app.Application

class HelpAgentApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.get(this)
    }
}
