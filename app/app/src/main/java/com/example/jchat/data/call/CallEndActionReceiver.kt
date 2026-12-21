package com.example.jchat.data.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.jchat.JChatApplication
import com.example.jchat.data.push.CallNotificationPublisher

class CallEndActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != CallNotificationPublisher.ACTION_DECLINE) return
        val callId = intent.getStringExtra(CallNotificationPublisher.EXTRA_CALL_ID)
            ?: return
        (context.applicationContext as JChatApplication).endCallFromNotification(callId)
    }
}
