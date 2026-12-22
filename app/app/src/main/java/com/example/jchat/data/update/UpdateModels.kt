package com.example.jchat.data.update

data class GithubRelease(
    val tagName: String,
    val name: String,
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val sha256: String?,
    val releaseUrl: String
)

data class UpdateCheckResult(
    val release: GithubRelease,
    val updateAvailable: Boolean
)
