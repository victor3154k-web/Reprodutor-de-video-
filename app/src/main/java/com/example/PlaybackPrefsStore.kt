package com.example

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistência local leve (SharedPreferences + JSON) para favoritos, histórico recente,
 * última posição reproduzida ("Continuar assistindo") e preferências de interface/motor.
 */
internal class PlaybackPrefsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    enum class EnginePreference {
        AUTO,
        HARDWARE,
        FFMPEG,
        CHROME,
        SOFTWARE
    }

    enum class SortOrder {
        DATE_DESC,
        DATE_ASC,
        NAME_ASC,
        NAME_DESC,
        DURATION_DESC,
        SIZE_DESC
    }

    data class HistoryEntry(
        val uriString: String,
        val displayName: String,
        val mimeType: String?,
        val durationMs: Long,
        val sizeBytes: Long,
        val lastPositionMs: Long,
        val lastPlayedAt: Long
    )

    var enginePreference: EnginePreference
        get() = runCatching {
            EnginePreference.valueOf(prefs.getString(KEY_ENGINE, EnginePreference.AUTO.name) ?: EnginePreference.AUTO.name)
        }.getOrDefault(EnginePreference.AUTO)
        set(value) = prefs.edit().putString(KEY_ENGINE, value.name).apply()

    var showAdvancedEngines: Boolean
        get() = prefs.getBoolean(KEY_SHOW_ADVANCED_ENGINES, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_ADVANCED_ENGINES, value).apply()

    var resumeEnabled: Boolean
        get() = prefs.getBoolean(KEY_RESUME_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_RESUME_ENABLED, value).apply()

    var loopDefault: Boolean
        get() = prefs.getBoolean(KEY_LOOP_DEFAULT, false)
        set(value) = prefs.edit().putBoolean(KEY_LOOP_DEFAULT, value).apply()

    var isGridView: Boolean
        get() = prefs.getBoolean(KEY_IS_GRID_VIEW, false)
        set(value) = prefs.edit().putBoolean(KEY_IS_GRID_VIEW, value).apply()

    var sortOrder: SortOrder
        get() = runCatching {
            SortOrder.valueOf(prefs.getString(KEY_SORT_ORDER, SortOrder.DATE_DESC.name) ?: SortOrder.DATE_DESC.name)
        }.getOrDefault(SortOrder.DATE_DESC)
        set(value) = prefs.edit().putString(KEY_SORT_ORDER, value.name).apply()

    var overlayPromptShown: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_PROMPT_SHOWN, false)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_PROMPT_SHOWN, value).apply()

    fun getFavorites(): Set<String> {
        return prefs.getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()
    }

    fun isFavorite(uriString: String): Boolean = getFavorites().contains(uriString)

    fun toggleFavorite(uriString: String): Boolean {
        val updated = getFavorites().toMutableSet()
        val added = if (updated.contains(uriString)) {
            updated.remove(uriString)
            false
        } else {
            updated.add(uriString)
            true
        }
        prefs.edit().putStringSet(KEY_FAVORITES, updated).apply()
        return added
    }

    fun setFavorite(uriString: String, favorite: Boolean) {
        val updated = getFavorites().toMutableSet()
        if (favorite) updated.add(uriString) else updated.remove(uriString)
        prefs.edit().putStringSet(KEY_FAVORITES, updated).apply()
    }

    fun getHistory(): List<HistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val uri = obj.optString("uri")
                    if (uri.isBlank()) continue
                    add(
                        HistoryEntry(
                            uriString = uri,
                            displayName = obj.optString("name", "Vídeo"),
                            mimeType = obj.optString("mime").takeIf { it.isNotBlank() },
                            durationMs = obj.optLong("duration", 0L),
                            sizeBytes = obj.optLong("size", -1L),
                            lastPositionMs = obj.optLong("position", 0L),
                            lastPlayedAt = obj.optLong("playedAt", 0L)
                        )
                    )
                }
            }.sortedByDescending { it.lastPlayedAt }
        }.getOrDefault(emptyList())
    }

    fun getSavedPosition(uriString: String): Long {
        if (!resumeEnabled) return 0L
        val entry = getHistory().firstOrNull { it.uriString == uriString } ?: return 0L
        return if (isEligibleForContinueWatching(entry)) entry.lastPositionMs else 0L
    }

    fun getContinueWatchingItems(limit: Int = 10): List<HistoryEntry> {
        if (!resumeEnabled) return emptyList()
        return getHistory()
            .filter { isEligibleForContinueWatching(it) }
            .take(limit)
    }

    fun resetPosition(uriString: String) {
        val current = getHistory().toMutableList()
        val idx = current.indexOfFirst { it.uriString == uriString }
        if (idx < 0) return
        val existing = current[idx]
        current[idx] = existing.copy(lastPositionMs = 0L)
        saveHistoryList(current)
    }

    fun removeHistoryEntry(uriString: String) {
        val filtered = getHistory().filterNot { it.uriString == uriString }
        saveHistoryList(filtered)
    }

    fun upsertHistory(entry: HistoryEntry) {
        val current = getHistory().filterNot { it.uriString == entry.uriString }.toMutableList()
        current.add(0, entry)
        saveHistoryList(current.take(MAX_HISTORY_ITEMS))
    }

    private fun saveHistoryList(items: List<HistoryEntry>) {
        val trimmed = items.take(MAX_HISTORY_ITEMS)
        val array = JSONArray()
        trimmed.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("uri", item.uriString)
                    put("name", item.displayName)
                    put("mime", item.mimeType ?: "")
                    put("duration", item.durationMs)
                    put("size", item.sizeBytes)
                    put("position", item.lastPositionMs)
                    put("playedAt", item.lastPlayedAt)
                }
            )
        }
        prefs.edit().putString(KEY_HISTORY, array.toString()).apply()
    }

    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    fun saveQueue(items: List<PlaybackQueueManager.QueueItem>, currentIndex: Int) {
        val trimmed = items.take(MAX_SAVED_QUEUE_ITEMS)
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_SAVED_QUEUE).remove(KEY_SAVED_QUEUE_INDEX).apply()
            return
        }
        val array = JSONArray()
        trimmed.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("uri", item.uri.toString())
                    put("name", item.displayName)
                    put("mime", item.mimeType ?: "")
                    put("folder", item.sourceFolder ?: "")
                }
            )
        }
        val safeIdx = currentIndex.coerceIn(0, trimmed.lastIndex)
        prefs.edit()
            .putString(KEY_SAVED_QUEUE, array.toString())
            .putInt(KEY_SAVED_QUEUE_INDEX, safeIdx)
            .apply()
    }

    fun loadQueue(): Pair<List<PlaybackQueueManager.QueueItem>, Int> {
        val raw = prefs.getString(KEY_SAVED_QUEUE, null) ?: return emptyList<PlaybackQueueManager.QueueItem>() to -1
        val items = runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val uriStr = obj.optString("uri")
                    if (uriStr.isBlank()) continue
                    val parsed = android.net.Uri.parse(uriStr)
                    add(
                        PlaybackQueueManager.QueueItem(
                            uri = parsed,
                            displayName = obj.optString("name", "Vídeo"),
                            mimeType = obj.optString("mime").takeIf { it.isNotBlank() },
                            sourceFolder = obj.optString("folder").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
        if (items.isEmpty()) return emptyList<PlaybackQueueManager.QueueItem>() to -1
        val idx = prefs.getInt(KEY_SAVED_QUEUE_INDEX, 0).coerceIn(0, items.lastIndex)
        return items to idx
    }

    fun clearSavedQueue() {
        prefs.edit().remove(KEY_SAVED_QUEUE).remove(KEY_SAVED_QUEUE_INDEX).apply()
    }

    companion object {
        private const val PREFS_NAME = "mediadoc_app_prefs"
        private const val KEY_ENGINE = "engine_preference"
        private const val KEY_SHOW_ADVANCED_ENGINES = "show_advanced_engines"
        private const val KEY_RESUME_ENABLED = "resume_enabled"
        private const val KEY_LOOP_DEFAULT = "loop_default"
        private const val KEY_IS_GRID_VIEW = "is_grid_view"
        private const val KEY_SORT_ORDER = "sort_order"
        private const val KEY_OVERLAY_PROMPT_SHOWN = "overlay_prompt_shown"
        private const val KEY_FAVORITES = "favorite_uris"
        private const val KEY_HISTORY = "playback_history_json"
        private const val KEY_SAVED_QUEUE = "saved_queue_json"
        private const val KEY_SAVED_QUEUE_INDEX = "saved_queue_index"
        const val MAX_HISTORY_ITEMS = 40
        const val MAX_SAVED_QUEUE_ITEMS = 100
        const val MIN_RESUME_POSITION_MS = 3_000L
        const val END_MARGIN_MS = 4_000L
        const val MAX_CONTINUE_PERCENT = 95

        /**
         * Descarta vídeos com progresso insignificante (< 3s) ou praticamente concluídos
         * (>= 95% ou nos últimos 4s).
         */
        fun isEligibleForContinueWatching(entry: HistoryEntry): Boolean {
            if (entry.lastPositionMs < MIN_RESUME_POSITION_MS) return false
            if (entry.durationMs > 0L) {
                if (entry.lastPositionMs >= entry.durationMs - END_MARGIN_MS) return false
                val pct = computeProgressPercent(entry.lastPositionMs, entry.durationMs)
                if (pct >= MAX_CONTINUE_PERCENT) return false
            }
            return true
        }

        fun computeProgressPercent(positionMs: Long, durationMs: Long): Int {
            if (durationMs <= 0L || positionMs <= 0L) return 0
            return ((positionMs * 100L) / durationMs).toInt().coerceIn(0, 100)
        }
    }
}
