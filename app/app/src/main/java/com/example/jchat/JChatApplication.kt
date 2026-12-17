package com.example.jchat

import android.app.Application
import android.app.Activity
import android.os.Bundle
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.media.AudioPlaybackManager

class JChatApplication : Application() {
    private var startedActivities = 0

    lateinit var localChatStore: SqlCipherChatStore
        private set
    val gifImageLoader: ImageLoader by lazy {
        ImageLoader.Builder(this)
            .components { add(AnimatedImageDecoder.Factory()) }
            .build()
    }
    val audioPlaybackManager: AudioPlaybackManager by lazy {
        AudioPlaybackManager(this)
    }

    @Volatile
    var isForeground: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        localChatStore = SqlCipherChatStore(this).also { it.open() }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                isForeground = startedActivities > 0
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                isForeground = startedActivities > 0
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
