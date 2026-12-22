package com.example.jchat.data.update

import com.example.jchat.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class GithubReleaseService(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    suspend fun checkForUpdate(installedVersion: String): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            val url = "https://api.github.com/repos/" +
                "${BuildConfig.JCHAT_GITHUB_OWNER}/${BuildConfig.JCHAT_GITHUB_REPOSITORY}/releases/latest"
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "JChat-Android")
                .build()

            httpClient.newCall(request).execute().use { response ->
                val responseBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = runCatching { JSONObject(responseBody).optString("message") }
                        .getOrNull()
                        ?.takeIf(String::isNotBlank)
                    throw IOException(
                        detail ?: "GitHub respondió con el código HTTP ${response.code}."
                    )
                }

                val release = parseRelease(JSONObject(responseBody))
                UpdateCheckResult(
                    release = release,
                    updateAvailable = compareReleaseVersions(
                        release.tagName,
                        installedVersion
                    ) > 0
                )
            }
        }

    private fun parseRelease(json: JSONObject): GithubRelease {
        val tagName = json.optString("tag_name")
            .takeIf(String::isNotBlank)
            ?: throw IOException("El release de GitHub no contiene tag_name.")
        val assets = json.optJSONArray("assets")
            ?: throw IOException("El release no contiene archivos APK.")
        val apkAssets = (0 until assets.length())
            .mapNotNull { assets.optJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
        val apk = apkAssets.firstOrNull {
            it.optString("name").equals("jchat-release.apk", ignoreCase = true)
        } ?: apkAssets.singleOrNull()
            ?: throw IOException(
                if (apkAssets.isEmpty()) {
                    "El release no incluye un archivo APK."
                } else {
                    "El release contiene varios APK; publica uno llamado jchat-release.apk."
                }
            )
        val apkUrl = apk.optString("browser_download_url")
        if (!apkUrl.startsWith("https://github.com/")) {
            throw IOException("La URL del APK de GitHub no es válida.")
        }
        val digestValue = apk.optString("digest").takeIf(String::isNotBlank)
        val sha256 = digestValue
            ?.removePrefix("sha256:")
            ?.takeIf { it.matches(Regex("^[a-fA-F0-9]{64}$")) }
            ?.lowercase()
        val releaseUrl = json.optString("html_url")
            .takeIf { it.startsWith("https://github.com/") }
            ?: throw IOException("La URL del release de GitHub no es válida.")

        return GithubRelease(
            tagName = tagName,
            name = json.optString("name").ifBlank { tagName },
            notes = json.optString("body").trim(),
            apkName = apk.optString("name"),
            apkUrl = apkUrl,
            sha256 = sha256,
            releaseUrl = releaseUrl
        )
    }

    companion object {
        private fun defaultHttpClient() = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
