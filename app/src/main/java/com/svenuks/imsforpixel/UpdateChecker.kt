package com.svenuks.imsforpixel

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val version: String,
    val url: String,
    val notes: String
)

object UpdateChecker {
    private const val RELEASES_API_URL = "https://api.github.com/repos/svenuks/ImsForPixel/releases/latest"
    private const val FALLBACK_RELEASES_URL = "https://github.com/svenuks/ImsForPixel/releases/latest"

    fun checkLatestRelease(currentVersion: String = BuildConfig.VERSION_NAME): Result<UpdateInfo?> {
        return try {
            val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ImsForPixel/$currentVersion")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    return Result.failure(Exception("HTTP $code"))
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").trim()
                val htmlUrl = json.optString("html_url", FALLBACK_RELEASES_URL).ifBlank { FALLBACK_RELEASES_URL }
                val notes = json.optString("body", "").trim()

                if (tag.isNotEmpty() && isNewerVersion(tag, currentVersion)) {
                    Result.success(UpdateInfo(version = tag, url = htmlUrl, notes = notes))
                } else {
                    Result.success(null)
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun isNewerVersion(remote: String, local: String): Boolean {
        val remoteParts = parseVersionParts(remote)
        val localParts = parseVersionParts(local)
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun parseVersionParts(version: String): List<Int> {
        return version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore("-")
            .split(".")
            .map { it.toIntOrNull() ?: 0 }
    }
}
