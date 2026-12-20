package com.example.kineto.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.kineto.BuildConfig
import com.example.kineto.R
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lightweight GitHub release checker. Network errors, rate limits and bad responses
 * fail quietly so background checks never disturb an active transfer.
 */
object UpdateChecker {

    private const val TAG = "UpdateChecker"
    private const val RELEASE_API =
        "https://api.github.com/repos/atharvakhade2007-cyber/kineto/releases/latest"
    private const val PREFS_NAME = "kineto_update_prefs"
    private const val KEY_LAST_NOTIFIED = "last_notified_tag"
    private const val CHANNEL_ID = "kineto_updates"
    private const val NOTIFICATION_ID = 4201

    data class Release(
        val tagName: String,
        val version: String,
        val htmlUrl: String,
        val apkUrl: String?,
        val draft: Boolean,
        val prerelease: Boolean
    )

    sealed class CheckResult {
        data class Available(val release: Release, val notified: Boolean) : CheckResult()
        object UpToDate : CheckResult()
        object Failed : CheckResult()
    }

    /** Checks GitHub and posts one notification per new release tag. */
    fun checkForUpdates(context: Context): CheckResult {
        val app = context.applicationContext
        val release = fetchLatestRelease() ?: return CheckResult.Failed
        if (release.draft || release.prerelease) return CheckResult.UpToDate
        if (!isNewer(release.version, BuildConfig.VERSION_NAME)) return CheckResult.UpToDate
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val alreadyNotified = prefs.getString(KEY_LAST_NOTIFIED, null) == release.tagName
        if (alreadyNotified) return CheckResult.Available(release, notified = false)
        val posted = postNotification(app, release)
        if (posted) {
            prefs.edit().putString(KEY_LAST_NOTIFIED, release.tagName).apply()
        }
        return CheckResult.Available(release, notified = posted)
    }

    /** Strips a leading v or V from a tag or version name. */
    fun normalizeVersion(raw: String): String {
        var value = raw.trim()
        if (value.startsWith("v") || value.startsWith("V")) value = value.substring(1)
        return value.trim()
    }

    /** Numeric semantic comparison: 1.2.1 > 1.2.0, 1.10 > 1.9, 2 == 2.0.0. */
    fun isNewer(remote: String, current: String): Boolean {
        val a = numericParts(remote)
        val b = numericParts(current)
        val count = maxOf(a.size, b.size)
        for (index in 0 until count) {
            val left = a.getOrElse(index) { 0L }
            val right = b.getOrElse(index) { 0L }
            if (left != right) return left > right
        }
        return false
    }

    private fun numericParts(version: String): List<Long> {
        val clean = normalizeVersion(version)
            .substringBefore('-')
            .substringBefore('+')
        if (clean.isEmpty()) return emptyList()
        return clean.split('.').map { part ->
            part.takeWhile { it.isDigit() }.toLongOrNull() ?: 0L
        }
    }

    private fun fetchLatestRelease(): Release? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "Kineto-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                Log.d(TAG, "GitHub release check returned HTTP $code")
                return null
            }
            val body = connection.inputStream.bufferedReader().use(BufferedReader::readText)
            parseRelease(JSONObject(body))
        } catch (e: Exception) {
            Log.d(TAG, "GitHub release check failed", e)
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun parseRelease(json: JSONObject): Release? {
        val tag = json.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val htmlUrl = json.optString("html_url").trim()
        if (htmlUrl.isEmpty()) return null
        var apkUrl: String? = null
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (index in 0 until assets.length()) {
                val asset = assets.optJSONObject(index) ?: continue
                val name = asset.optString("name")
                if (!name.endsWith(".apk", ignoreCase = true)) continue
                val url = asset.optString("browser_download_url").trim()
                if (url.isNotEmpty()) {
                    apkUrl = url
                    break
                }
            }
        }
        return Release(
            tagName = tag,
            version = normalizeVersion(tag),
            htmlUrl = htmlUrl,
            apkUrl = apkUrl,
            draft = json.optBoolean("draft", false),
            prerelease = json.optBoolean("prerelease", false)
        )
    }

    private fun postNotification(context: Context, release: Release): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Kineto updates",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "New Kineto releases on GitHub"
            }
            val system = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            system.createNotificationChannel(channel)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val releaseUri = Uri.parse(release.htmlUrl)
        val openRelease = PendingIntent.getActivity(
            context,
            4100,
            Intent(Intent.ACTION_VIEW, releaseUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            flags
        )

        val downloadIntent = Intent(context, UpdateActionReceiver::class.java).apply {
            action = UpdateActionReceiver.ACTION_DOWNLOAD
            putExtra(UpdateActionReceiver.EXTRA_APK_URL, release.apkUrl)
            putExtra(UpdateActionReceiver.EXTRA_RELEASE_URL, release.htmlUrl)
            putExtra(UpdateActionReceiver.EXTRA_VERSION, release.version)
        }
        val downloadPending = PendingIntent.getBroadcast(context, 4101, downloadIntent, flags)

        val viewRelease = PendingIntent.getActivity(
            context,
            4102,
            Intent(Intent.ACTION_VIEW, releaseUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            flags
        )

        val text = "Tap to download the latest release from GitHub."
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_kineto)
            .setColor(0xFFFFFFFF.toInt())
            .setContentTitle("Kineto v${release.version} is available")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openRelease)
            .addAction(android.R.drawable.stat_sys_download, "Download", downloadPending)
            .addAction(android.R.drawable.ic_menu_view, "View release", viewRelease)
            .build()
        return try {
            manager.notify(NOTIFICATION_ID, notification)
            true
        } catch (e: SecurityException) {
            Log.d(TAG, "Notification permission not granted", e)
            false
        } catch (e: Exception) {
            Log.w(TAG, "Could not post update notification", e)
            false
        }
    }
}
