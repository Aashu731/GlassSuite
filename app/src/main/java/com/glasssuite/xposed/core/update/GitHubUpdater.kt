package com.glasssuite.xposed.core.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.glasssuite.xposed.BuildConfig
import com.glasssuite.xposed.R
import org.json.JSONObject
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Lightweight GitHub Release update checker for the **GlassSuite companion app ONLY**.
 *
 * Queries `https://api.github.com/repos/Aashu731/GlassSuite/releases/latest` on a background thread
 * (never loaded or invoked inside hooked Instagram or WhatsApp processes), surfaces an in-app
 * Material 3 update banner, and posts a system notification once per new release tag.
 */
internal object GitHubUpdater {

    const val OWNER = "Aashu731"
    const val REPO = "GlassSuite"
    const val REPO_URL = "https://github.com/$OWNER/$REPO"
    const val RELEASES_URL = "https://github.com/$OWNER/$REPO/releases"
    private const val LATEST_API_URL = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"

    private const val CHANNEL_ID = "glasssuite_updates"
    private const val NOTIFICATION_ID = 1001

    private const val KEY_LAST_CHECK_MS = "gh_last_check_ms"
    private const val KEY_CACHED_TAG = "gh_cached_tag"
    private const val KEY_CACHED_TITLE = "gh_cached_title"
    private const val KEY_CACHED_NOTES = "gh_cached_notes"
    private const val KEY_CACHED_HTML_URL = "gh_cached_html_url"
    private const val KEY_CACHED_APK_URL = "gh_cached_apk_url"
    private const val KEY_NOTIFIED_TAG = "gh_notified_tag"

    private const val AUTO_CHECK_INTERVAL_MS = 15L * 60L * 1000L

    data class ReleaseInfo(
        val tagName: String,
        val title: String,
        val notes: String,
        val releasePageUrl: String,
        val apkDownloadUrl: String,
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Pure JVM semantic version comparison (`v1.0.2` > `1.0.1`, `1.1.0` > `1.0.9`).
     */
    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = parseVersionParts(remoteTag)
        val localParts = parseVersionParts(currentVersion)
        if (remoteParts.isEmpty() || localParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    internal fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return emptyList()
        val parts = cleaned.split('.')
        val nums = ArrayList<Int>(parts.size)
        for (p in parts) {
            val n = p.toIntOrNull() ?: return emptyList()
            nums += n
        }
        return nums
    }

    fun readCachedUpdate(prefs: SharedPreferences): ReleaseInfo? {
        val tag = prefs.getString(KEY_CACHED_TAG, null)?.takeIf { it.isNotBlank() } ?: return null
        if (!isNewerVersion(tag, BuildConfig.VERSION_NAME)) return null
        val htmlUrl = prefs.getString(KEY_CACHED_HTML_URL, RELEASES_URL) ?: RELEASES_URL
        return ReleaseInfo(
            tagName = tag,
            title = prefs.getString(KEY_CACHED_TITLE, "GlassSuite $tag") ?: "GlassSuite $tag",
            notes = prefs.getString(KEY_CACHED_NOTES, "") ?: "",
            releasePageUrl = htmlUrl,
            apkDownloadUrl = prefs.getString(KEY_CACHED_APK_URL, htmlUrl) ?: htmlUrl,
        )
    }

    fun checkForUpdates(
        context: Context,
        prefs: SharedPreferences,
        force: Boolean = false,
        onResult: (update: ReleaseInfo?, upToDate: Boolean, error: String?) -> Unit,
    ) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (!force && now - lastCheck < AUTO_CHECK_INTERVAL_MS) {
            val cached = readCachedUpdate(prefs)
            onResult(cached, cached == null, null)
            return
        }

        executor.execute {
            val outcome = runCatching { fetchLatestRelease() }
            outcome.onSuccess { release ->
                prefs.edit()
                    .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                    .putString(KEY_CACHED_TAG, release.tagName)
                    .putString(KEY_CACHED_TITLE, release.title)
                    .putString(KEY_CACHED_NOTES, release.notes)
                    .putString(KEY_CACHED_HTML_URL, release.releasePageUrl)
                    .putString(KEY_CACHED_APK_URL, release.apkDownloadUrl)
                    .apply()

                val isNewer = isNewerVersion(release.tagName, BuildConfig.VERSION_NAME)
                val available = if (isNewer) release else null
                if (available != null) {
                    maybePostSystemNotification(appContext, prefs, available)
                }
                mainHandler.post {
                    onResult(available, !isNewer, null)
                }
            }.onFailure { err ->
                mainHandler.post {
                    onResult(readCachedUpdate(prefs), false, err.message ?: "Network error")
                }
            }
        }
    }

    private fun fetchLatestRelease(): ReleaseInfo {
        val conn = (URL(LATEST_API_URL).openConnection() as HttpsURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6500
            readTimeout = 6500
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "GlassSuite/${BuildConfig.VERSION_NAME}")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("GitHub API returned HTTP $code")
            }
            val bodyText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(bodyText)
            val tag = json.optString("tag_name", "").trim()
            if (tag.isEmpty()) throw IllegalStateException("Missing tag_name in GitHub response")
            val htmlUrl = json.optString("html_url", RELEASES_URL).ifBlank { RELEASES_URL }
            val title = json.optString("name", "GlassSuite $tag").ifBlank { "GlassSuite $tag" }
            val rawNotes = json.optString("body", "").trim()

            var apkUrl = htmlUrl
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    val dl = asset.optString("browser_download_url", "")
                    if (name.endsWith(".apk", ignoreCase = true) && dl.isNotBlank()) {
                        apkUrl = dl
                        break
                    }
                }
            }

            ReleaseInfo(
                tagName = tag,
                title = title,
                notes = summarizeNotes(rawNotes),
                releasePageUrl = htmlUrl,
                apkDownloadUrl = apkUrl,
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun summarizeNotes(raw: String): String {
        if (raw.isBlank()) return "A new release of GlassSuite is ready on GitHub."
        val cleanLines = raw.lineSequence()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    !line.startsWith("#") &&
                    !line.startsWith("---") &&
                    !line.startsWith("*Made By", ignoreCase = true)
            }
            .map { it.removePrefix("- ").removePrefix("* ").replace("**", "") }
            .take(3)
            .toList()
        return if (cleanLines.isEmpty()) {
            "Tap to download the latest APK from GitHub Releases."
        } else {
            cleanLines.joinToString("\n")
        }
    }

    private fun maybePostSystemNotification(
        context: Context,
        prefs: SharedPreferences,
        release: ReleaseInfo,
    ) {
        if (prefs.getString(KEY_NOTIFIED_TAG, null) == release.tagName) return
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return

        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "GlassSuite Updates",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Notifies when a new GlassSuite update is published on GitHub"
            }
            nm.createNotificationChannel(channel)

            val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse(release.releasePageUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pending = PendingIntent.getActivity(
                context,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("GlassSuite ${release.tagName} Available")
                .setContentText("Tap to view release notes and download from GitHub.")
                .setStyle(NotificationCompat.BigTextStyle().bigText(release.notes))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()

            nm.notify(NOTIFICATION_ID, notification)
            prefs.edit().putString(KEY_NOTIFIED_TAG, release.tagName).apply()
        }
    }
}
