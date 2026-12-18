package com.example.jchat.data.local

data class CallAccessRule(
    val serverOrigin: String,
    val localAccountId: String,
    val ownerIdentityId: String,
    val peerIdentityId: String,
    val allowed: Boolean,
    val blocked: Boolean,
    val updatedAt: Long
) {
    val canCall: Boolean
        get() = allowed && !blocked
}
