package com.example.jchat

import android.app.Application
import com.example.jchat.data.local.SqlCipherChatStore

class JChatApplication : Application() {
    lateinit var localChatStore: SqlCipherChatStore
        private set

    override fun onCreate() {
        super.onCreate()
        localChatStore = SqlCipherChatStore(this).also { it.open() }
    }
}
