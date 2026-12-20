package com.example.kineto.update

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.util.Log

/** Handles the Download action on the update notification. */
class UpdateActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DOWNLOAD) return
        val apkUrl = intent.getStringExtra(EXTRA_APK_URL)
        val releaseUrl = intent.getStringExtra(EXTRA_RELEASE_URL)
        val version = intent.getStringExtra(EXTRA_VERSION).orEmpty().trim()
        if (!apkUrl.isNullOrBlank()) {
            val started = try {
                val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                if (manager == null) {
                    false
                } else {
                    val safeVersion = version.takeIf { it.isNotBlank() } ?: "latest"
                    val request = DownloadManager.Request(Uri.parse(apkUrl))
                        .setTitle(if (version.isBlank()) "Kineto" else "Kineto v$version")
                        .setDescription("Downloading the latest Kineto APK")
                        .setMimeType("application/vnd.android.package-archive")
                        .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        .setAllowedOverMetered(true)
                        .setAllowedOverRoaming(false)
                        .setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS,
                            "Kineto-$safeVersion.apk"
                        )
                    manager.enqueue(request)
                    true
                }
            } catch (e: Exception) {
                Log.w("UpdateActionReceiver", "Download could not start", e)
                false
            }
            if (started) return
        }
        openInBrowser(context, releaseUrl)
    }

    private fun openInBrowser(context: Context, rawUrl: String?) {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    companion object {
        const val ACTION_DOWNLOAD = "com.example.kineto.update.action.DOWNLOAD"
        const val EXTRA_APK_URL = "apk_url"
        const val EXTRA_RELEASE_URL = "release_url"
        const val EXTRA_VERSION = "version"
    }
}
