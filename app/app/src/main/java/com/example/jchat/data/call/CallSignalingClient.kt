package com.example.jchat.data.call

import com.example.jchat.data.realtime.CallEventType
import com.example.jchat.data.realtime.CallSignal
import org.json.JSONObject

internal interface CallSignalingClient {
    suspend fun startVoiceCall(conversationId: String): CallSignal

    fun isIncomingCall(signal: CallSignal): Boolean

    fun sendCallEvent(
        type: CallEventType,
        context: CallSignal,
        payload: JSONObject? = null
    ): Boolean

    fun clearActiveCall(callId: String)
}
