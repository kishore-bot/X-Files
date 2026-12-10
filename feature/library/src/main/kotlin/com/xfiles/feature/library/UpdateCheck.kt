package com.xfiles.feature.library

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The latest published release: its version without a leading "v", and the page to open to get it. */
internal data class LatestRelease(val version: String, val url: String)

/**
 * Asks GitHub for the latest Xfiles release, only when the user taps "Check for updates" — the app never
 * contacts the network on its own. The request carries a generic User-Agent and no personal information.
 * The Google Play build never calls this; it opens its Play page instead (BuildConfig.PLAY_STORE).
 */
internal object UpdateCheck {
    private const val LATEST = "https://api.github.com/repos/kishore-bot/X-Files/releases/latest"
    private const val RELEASES = "https://github.com/kishore-bot/X-Files/releases/latest"

    suspend fun latest(): Result<LatestRelease> = withContext(Dispatchers.IO) {
        runCatching {
            val connection = (URL(LATEST).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Xfiles")
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    error("GitHub returned ${connection.responseCode}")
                }
                val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                LatestRelease(
                    version = json.getString("tag_name").removePrefix("v"),
                    url = json.optString("html_url").ifBlank { RELEASES },
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    /**
     * True when [remote] is a strictly newer SemVer than [current] (both without a leading "v"). A build with a
     * pre-release label (1.0.1-beta.02) ranks below the same core release (1.0.1), matching the release workflow.
     */
    fun isNewer(remote: String, current: String): Boolean {
        fun split(v: String): Pair<List<Int>, String> {
            val dash = v.indexOf('-')
            val core = if (dash >= 0) v.substring(0, dash) else v
            val pre = if (dash >= 0) v.substring(dash + 1) else ""
            return core.split('.').map { it.trim().toIntOrNull() ?: 0 } to pre
        }
        val (remoteCore, remotePre) = split(remote)
        val (currentCore, currentPre) = split(current)
        for (i in 0 until maxOf(remoteCore.size, currentCore.size)) {
            val r = remoteCore.getOrElse(i) { 0 }
            val c = currentCore.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        // Same core version: a final release (no label) outranks any pre-release of it.
        if (remotePre.isEmpty() != currentPre.isEmpty()) return remotePre.isEmpty()
        return remotePre > currentPre
    }
}
