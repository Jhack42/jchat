package com.example.jchat

import android.app.Application
import android.app.Activity
import android.os.Bundle
import com.example.jchat.data.local.SqlCipherChatStore

class JChatApplication : Application() {
    lateinit var localChatStore: SqlCipherChatStore
        private set

    @Volatile
    var isForeground: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        localChatStore = SqlCipherChatStore(this).also { it.open() }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                isForeground = true
            }

            override fun onActivityStopped(activity: Activity) {
                isForeground = false
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
