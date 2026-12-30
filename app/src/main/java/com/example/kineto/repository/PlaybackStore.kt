package com.example.kineto.repository

import android.content.Context
import android.util.Log
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Small on-phone store for "Continue watching" video positions.
 *
 * Entries are keyed by lower-cased file name plus byte size, so the PC browser and the
 * phone player find the same record for the same video. Positions under 5 seconds or at
 * 95% or more of the duration are cleared instead of saved.
 */
object PlaybackStore {

    private const val TAG = "PlaybackStore"
    private const val FILE_NAME = "playback_positions.json"
    private const val MAX_ENTRIES = 200
    private const val MIN_RESUME_MS = 5_000L
    private const val FINISH_PERCENT = 95

    data class Position(
        val key: String,
        val positionMs: Long,
        val durationMs: Long,
        val updatedAt: Long
    )

    private val positions = ConcurrentHashMap<String, Position>()

    @Volatile
    private var appContext: Context? = null

    fun keyFor(name: String, sizeBytes: Long): String =
        name.trim().lowercase() + "|" + sizeBytes.coerceAtLeast(0L)

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        load(ctx)
    }

    @Synchronized
    fun get(context: Context, key: String): Position? {
        if (key.isBlank()) return null
        ensureLoaded(context)
        return positions[key]
    }

    /**
     * Saves a position, or clears the entry when [positionMs] is below 5 seconds or at
     * 95% or more of [durationMs]. Returns the stored entry, or null when cleared.
     */
    @Synchronized
    fun save(context: Context, key: String, positionMs: Long, durationMs: Long): Position? {
        if (key.isBlank()) return null
        ensureLoaded(context)
        // Incognito keeps no watch position on disk or in memory.
        if (com.example.kineto.prefs.AppPreferences.isIncognito(context)) return null
        val duration = durationMs.coerceAtLeast(0L)
        val position = positionMs.coerceAtLeast(0L)
        val finished = duration > 0L && position * 100L >= duration * FINISH_PERCENT
        if (position < MIN_RESUME_MS || finished) {
            if (positions.remove(key) != null) persist(context)
            return null
        }
        val entry = Position(key, position, duration, System.currentTimeMillis())
        positions[key] = entry
        prune()
        persist(context)
        return entry
    }

    /** Drops every remembered watch position and removes the saved file. */
    @Synchronized
    fun clear(context: Context) {
        ensureLoaded(context)
        positions.clear()
        runCatching {
            val dir = context.applicationContext.filesDir
            File(dir, FILE_NAME).delete()
            File(dir, "$FILE_NAME.tmp").delete()
        }
    }

    private fun prune() {
        if (positions.size <= MAX_ENTRIES) return
        positions.values
            .sortedByDescending { it.updatedAt }
            .drop(MAX_ENTRIES)
            .forEach { positions.remove(it.key) }
    }

    private fun load(context: Context) {
        try {
            val file = File(context.filesDir, FILE_NAME)
            if (!file.exists()) return
            val root = JSONObject(file.readText())
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = root.optJSONObject(key) ?: continue
                val position = obj.optLong("positionMs", 0L)
                val duration = obj.optLong("durationMs", 0L)
                if (position < MIN_RESUME_MS) continue
                if (duration > 0L && position * 100L >= duration * FINISH_PERCENT) continue
                positions[key] = Position(
                    key = key,
                    positionMs = position,
                    durationMs = duration.coerceAtLeast(0L),
                    updatedAt = obj.optLong("updatedAt", 0L)
                )
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not read playback positions", e)
        } catch (e: JSONException) {
            Log.w(TAG, "Could not read playback positions", e)
        }
    }

    private fun persist(context: Context) {
        try {
            val root = JSONObject()
            positions.values.forEach { entry ->
                root.put(
                    entry.key,
                    JSONObject()
                        .put("positionMs", entry.positionMs)
                        .put("durationMs", entry.durationMs)
                        .put("updatedAt", entry.updatedAt)
                )
            }
            val target = File(context.filesDir, FILE_NAME)
            val temp = File(context.filesDir, "$FILE_NAME.tmp")
            temp.writeText(root.toString())
            if (!temp.renameTo(target)) {
                target.writeText(root.toString())
                temp.delete()
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not save playback positions", e)
        } catch (e: JSONException) {
            Log.w(TAG, "Could not save playback positions", e)
        }
    }
}
