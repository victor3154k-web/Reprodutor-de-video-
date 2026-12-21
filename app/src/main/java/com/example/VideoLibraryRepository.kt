package com.example

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.Collections
import java.util.Locale

/**
 * Repositório da biblioteca local de vídeos com:
 * - Leitura rápida via MediaStore.Video.Media
 * - Descoberta complementar em pastas padrão quando há acesso total (inclui vídeos detectados por magic bytes)
 * - Cache LRU em memória de miniaturas 16:9 compatível com Android 24+
 */
internal class VideoLibraryRepository(private val context: Context) {

    data class VideoItem(
        val uri: Uri,
        val displayName: String,
        val mimeType: String?,
        val durationMs: Long,
        val sizeBytes: Long,
        val dateAddedSec: Long,
        val width: Int,
        val height: Int,
        val folderPath: String,
        val folderName: String,
        val isDisguisedBinary: Boolean = false,
        val detectedFormatLabel: String? = null
    )

    data class VideoMetadata(
        val durationMs: Long,
        val width: Int,
        val height: Int
    )

    private val thumbCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024L) / 10L).toInt().coerceIn(4 * 1024, 32 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val metadataCache: LruCache<String, VideoMetadata> = LruCache(250)
    private val failedThumbKeys: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private var lastLoadedItems: List<VideoItem> = emptyList()
    private var lastLoadTimestampMs: Long = 0L
    private var lastLoadHadAllFiles: Boolean = false

    suspend fun loadVideos(hasAllFilesAccess: Boolean, force: Boolean = false): List<VideoItem> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (force) {
                failedThumbKeys.clear()
            } else if (
                lastLoadedItems.isNotEmpty() &&
                lastLoadHadAllFiles == hasAllFilesAccess &&
                (now - lastLoadTimestampMs) < SCAN_CACHE_TTL_MS
            ) {
                return@withContext lastLoadedItems
            }

            val byPath = LinkedHashMap<String, VideoItem>()
            val byUri = LinkedHashMap<String, VideoItem>()

            // 1. Consulta rápida ao MediaStore (funciona sem varredura pesada de disco)
            runCatching {
                val projection = buildList {
                    add(MediaStore.Video.Media._ID)
                    add(MediaStore.Video.Media.DISPLAY_NAME)
                    add(MediaStore.Video.Media.MIME_TYPE)
                    add(MediaStore.Video.Media.DURATION)
                    add(MediaStore.Video.Media.SIZE)
                    add(MediaStore.Video.Media.DATE_ADDED)
                    add(MediaStore.Video.Media.WIDTH)
                    add(MediaStore.Video.Media.HEIGHT)
                    add(MediaStore.Video.Media.DATA)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                    }
                }.toTypedArray()

                context.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
                    val durCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                    val sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
                    val dateCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
                    val widthCol = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                    val heightCol = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                    val dataCol = cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                    val bucketCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                    } else -1

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                        val rawPath = if (dataCol >= 0 && !cursor.isNull(dataCol)) cursor.getString(dataCol) else null
                        val name = (if (nameCol >= 0 && !cursor.isNull(nameCol)) cursor.getString(nameCol) else null)
                            ?.takeIf { it.isNotBlank() }
                            ?: rawPath?.substringAfterLast('/')
                            ?: "Vídeo $id"
                        val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
                        if (size <= 0L) continue
                        val duration = if (durCol >= 0 && !cursor.isNull(durCol)) cursor.getLong(durCol) else 0L
                        val date = if (dateCol >= 0 && !cursor.isNull(dateCol)) cursor.getLong(dateCol) else 0L
                        val width = if (widthCol >= 0 && !cursor.isNull(widthCol)) cursor.getInt(widthCol) else 0
                        val height = if (heightCol >= 0 && !cursor.isNull(heightCol)) cursor.getInt(heightCol) else 0
                        val mime = if (mimeCol >= 0 && !cursor.isNull(mimeCol)) cursor.getString(mimeCol) else "video/mp4"
                        val folderPath = rawPath?.substringBeforeLast('/', "") ?: ""
                        val folderName = (if (bucketCol >= 0 && !cursor.isNull(bucketCol)) cursor.getString(bucketCol) else null)
                            ?.takeIf { it.isNotBlank() }
                            ?: folderPath.substringAfterLast('/').ifBlank { "Vídeos" }

                        val normalizedPath = normalizePath(rawPath)
                        val item = VideoItem(
                            uri = uri,
                            displayName = name,
                            mimeType = mime,
                            durationMs = duration,
                            sizeBytes = size,
                            dateAddedSec = date,
                            width = width,
                            height = height,
                            folderPath = folderPath,
                            folderName = folderName
                        )
                        byUri[uri.toString()] = item
                        if (!normalizedPath.isNullOrBlank()) {
                            byPath[normalizedPath] = item
                        }
                    }
                }
            }.onFailure { err ->
                Log.w(TAG, "Consulta MediaStore falhou", err)
            }

            // 2. Complemento leve e não-recursivo em pastas acessíveis quando há acesso total
            //    (inclui vídeos renomeados ou sem extensão identificados por magic bytes)
            if (hasAllFilesAccess) {
                val root = Environment.getExternalStorageDirectory()
                val scanDirs = listOf(
                    File(root, "Movies"),
                    File(root, "Download"),
                    File(root, "DCIM/Camera"),
                    File(root, "DCIM")
                )
                var scannedFiles = 0
                for (dir in scanDirs) {
                    if (scannedFiles >= MAX_BINARY_SCAN_FILES) break
                    if (!dir.exists() || !dir.isDirectory || !dir.canRead()) continue
                    val files = runCatching { dir.listFiles() }.getOrNull() ?: continue
                    for (file in files) {
                        if (scannedFiles >= MAX_BINARY_SCAN_FILES) break
                        if (!file.isFile || !file.canRead() || file.length() <= 0L) continue
                        val normalized = normalizePath(file.absolutePath) ?: continue
                        if (byPath.containsKey(normalized)) continue
                        scannedFiles++
                        val detected = runCatching { VideoSignatureDetector.detect(file) }
                            .onFailure { Log.d(TAG, "Falha ao ler cabeçalho binário de arquivo") }
                            .getOrNull() ?: continue
                        val disguised = VideoSignatureDetector.isDisguisedExtension(file.name)
                        val uri = Uri.fromFile(file)
                        val dateSec = file.lastModified() / 1000L
                        val cachedMeta = metadataCache.get(metadataCacheKey(uri, file.length(), dateSec))
                        val item = VideoItem(
                            uri = uri,
                            displayName = file.name,
                            mimeType = detected.mimeType,
                            durationMs = cachedMeta?.durationMs ?: 0L,
                            sizeBytes = file.length(),
                            dateAddedSec = dateSec,
                            width = cachedMeta?.width ?: 0,
                            height = cachedMeta?.height ?: 0,
                            folderPath = dir.absolutePath,
                            folderName = dir.name,
                            isDisguisedBinary = disguised,
                            detectedFormatLabel = detected.formatLabel
                        )
                        byPath[normalized] = item
                        byUri[uri.toString()] = item
                    }
                }
            }

            val result = deduplicateVideos(byUri.values.toList())
            lastLoadedItems = result
            lastLoadTimestampMs = System.currentTimeMillis()
            lastLoadHadAllFiles = hasAllFilesAccess
            result
        }

    /**
     * Completa duração e resolução em background apenas para itens sem metadados
     * (típico de vídeos detectados por assinatura binária), sem bloquear a renderização inicial.
     */
    suspend fun enrichMissingMetadata(
        items: List<VideoItem>
    ): Map<String, VideoMetadata> = withContext(Dispatchers.IO) {
        val updates = LinkedHashMap<String, VideoMetadata>()
        val candidates = items.filter { it.durationMs <= 0L || (it.width <= 0 && it.height <= 0) }
            .take(MAX_METADATA_ENRICH_PER_PASS)

        for (item in candidates) {
            val key = metadataCacheKey(item.uri, item.sizeBytes, item.dateAddedSec)
            val cached = metadataCache.get(key)
            if (cached != null && cached.durationMs > 0L) {
                updates[item.uri.toString()] = cached
                continue
            }
            val meta = extractMetadataSafely(item.uri)
            if (meta != null) {
                metadataCache.put(key, meta)
                updates[item.uri.toString()] = meta
            }
        }
        if (updates.isNotEmpty()) {
            lastLoadedItems = lastLoadedItems.map { current ->
                val meta = updates[current.uri.toString()] ?: return@map current
                current.copy(
                    durationMs = if (meta.durationMs > 0L) meta.durationMs else current.durationMs,
                    width = if (meta.width > 0) meta.width else current.width,
                    height = if (meta.height > 0) meta.height else current.height
                )
            }
        }
        updates
    }

    private fun extractMetadataSafely(uri: Uri): VideoMetadata? {
        val retriever = MediaMetadataRetriever()
        return try {
            val attached = setDataSourceByFdOrFallback(retriever, uri)
            if (!attached) return null
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            if (dur > 0L || (w > 0 && h > 0)) VideoMetadata(dur, w, h) else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Anexa a fonte de vídeo usando FileDescriptor sempre que possível:
     * essencial para arquivos renomeados ou sem extensão (ex.: `clipe.shhshs`),
     * onde helpers baseados em extensão podem falhar.
     */
    private fun setDataSourceByFdOrFallback(retriever: MediaMetadataRetriever, uri: Uri): Boolean {
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "file" -> {
                val path = uri.path ?: return false
                val file = File(path)
                if (!file.isFile || !file.canRead()) return false
                runCatching {
                    FileInputStream(file).use { fis ->
                        retriever.setDataSource(fis.fd)
                    }
                    true
                }.recoverCatching {
                    retriever.setDataSource(path)
                    true
                }.getOrDefault(false)
            }
            "content" -> runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    retriever.setDataSource(pfd.fileDescriptor)
                    true
                } ?: false
            }.recoverCatching {
                retriever.setDataSource(context, uri)
                true
            }.getOrDefault(false)
            else -> false
        }
    }

    /**
     * Verifica rapidamente se uma URI (file:// ou content://) ainda existe e pode ser aberta,
     * evitando falhas ao tocar em itens removidos no histórico / Continuar assistindo.
     */
    fun isUriAccessible(uri: Uri): Boolean {
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "file" -> {
                val path = uri.path ?: return false
                val file = File(path)
                file.exists() && file.isFile && file.canRead() && file.length() > 0L
            }
            "content" -> runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            else -> false
        }
    }

    fun invalidateScanCache() {
        lastLoadTimestampMs = 0L
    }

    private fun metadataCacheKey(uri: Uri, sizeBytes: Long, dateSec: Long): String {
        return "${uri}|$sizeBytes|$dateSec"
    }

    fun hasCachedThumbnailFailure(uri: Uri): Boolean = failedThumbKeys.contains(uri.toString())

    suspend fun loadThumbnail(uri: Uri, targetWidth: Int = 360, targetHeight: Int = 202): Bitmap? {
        val key = uri.toString()
        thumbCache.get(key)?.let { return it }
        if (failedThumbKeys.contains(key)) return null

        return withContext(Dispatchers.IO) {
            val bitmap = runCatching {
                when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == "content" -> {
                        context.contentResolver.loadThumbnail(uri, Size(targetWidth, targetHeight), null)
                    }
                    uri.scheme == "file" && uri.path != null -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ThumbnailUtils.createVideoThumbnail(
                                File(uri.path!!),
                                Size(targetWidth, targetHeight),
                                null
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            ThumbnailUtils.createVideoThumbnail(
                                uri.path!!,
                                MediaStore.Images.Thumbnails.MINI_KIND
                            )
                        }
                    }
                    else -> null
                }
            }.getOrNull() ?: runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    if (!setDataSourceByFdOrFallback(retriever, uri)) return@runCatching null
                    val rawFrame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    if (rawFrame != null && (rawFrame.width > targetWidth * 2 || rawFrame.height > targetHeight * 2)) {
                        Bitmap.createScaledBitmap(rawFrame, targetWidth.coerceAtLeast(1), targetHeight.coerceAtLeast(1), true)
                    } else {
                        rawFrame
                    }
                } finally {
                    runCatching { retriever.release() }
                }
            }.onFailure {
                Log.d(TAG, "Miniatura indisponível para item")
            }.getOrNull()

            if (bitmap != null) {
                failedThumbKeys.remove(key)
                thumbCache.put(key, bitmap)
            } else {
                if (failedThumbKeys.size > MAX_FAILED_THUMB_CACHE) failedThumbKeys.clear()
                failedThumbKeys.add(key)
            }
            bitmap
        }
    }

    companion object {
        private const val TAG = "VideoLibraryRepo"
        private const val SCAN_CACHE_TTL_MS = 20_000L
        private const val MAX_METADATA_ENRICH_PER_PASS = 40
        private const val MAX_BINARY_SCAN_FILES = 400
        private const val MAX_FAILED_THUMB_CACHE = 300

        /**
         * Normaliza caminhos locais para deduplicação consistente entre MediaStore e descoberta binária.
         */
        fun normalizePath(rawPath: String?): String? {
            if (rawPath.isNullOrBlank()) return null
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) return null
            val canonical = runCatching { File(trimmed).canonicalPath }.getOrNull()
            return (canonical ?: trimmed.replace(Regex("/+"), "/"))
                .trimEnd('/')
                .ifBlank { "/" }
        }

        /**
         * Deduplica vídeos por URI e por caminho normalizado, mantendo o item mais completo
         * (ex.: com duração/resolução preenchidas).
         */
        fun deduplicateVideos(items: List<VideoItem>): List<VideoItem> {
            val result = mutableListOf<VideoItem>()
            val uriToIndex = HashMap<String, Int>()
            val pathToIndex = HashMap<String, Int>()

            for (candidate in items) {
                val uriKey = candidate.uri.toString()
                val filePath = when {
                    candidate.uri.scheme.equals("file", ignoreCase = true) -> candidate.uri.path
                    candidate.folderPath.isNotBlank() && candidate.displayName.isNotBlank() ->
                        "${candidate.folderPath.trimEnd('/')}/${candidate.displayName}"
                    else -> null
                }
                val pathKey = normalizePath(filePath)

                val existingIdx = uriToIndex[uriKey] ?: pathKey?.let { pathToIndex[it] }
                if (existingIdx == null) {
                    val idx = result.size
                    result.add(candidate)
                    uriToIndex[uriKey] = idx
                    if (pathKey != null) pathToIndex[pathKey] = idx
                } else {
                    val existing = result[existingIdx]
                    val candidateRicher = (candidate.durationMs > 0L && existing.durationMs <= 0L) ||
                        (candidate.width > 0 && existing.width <= 0)
                    if (candidateRicher) {
                        result[existingIdx] = candidate
                    }
                    uriToIndex[uriKey] = existingIdx
                    if (pathKey != null) pathToIndex[pathKey] = existingIdx
                }
            }
            return result
        }

        fun formatDuration(durationMs: Long): String {
            if (durationMs <= 0L) return "--:--"
            val totalSec = durationMs / 1000L
            val hours = totalSec / 3600L
            val minutes = (totalSec % 3600L) / 60L
            val seconds = totalSec % 60L
            return if (hours > 0L) {
                String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
            }
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 0L) return ""
            return when {
                bytes >= 1_073_741_824L -> String.format(Locale.ROOT, "%.2f GB", bytes / 1_073_741_824.0)
                bytes >= 1_048_576L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
                bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
                else -> "$bytes B"
            }
        }

        fun sortVideos(items: List<VideoItem>, order: PlaybackPrefsStore.SortOrder): List<VideoItem> {
            return when (order) {
                PlaybackPrefsStore.SortOrder.DATE_DESC -> items.sortedByDescending { it.dateAddedSec }
                PlaybackPrefsStore.SortOrder.DATE_ASC -> items.sortedBy { it.dateAddedSec }
                PlaybackPrefsStore.SortOrder.NAME_ASC -> items.sortedBy { it.displayName.lowercase(Locale.ROOT) }
                PlaybackPrefsStore.SortOrder.NAME_DESC -> items.sortedByDescending { it.displayName.lowercase(Locale.ROOT) }
                PlaybackPrefsStore.SortOrder.DURATION_DESC -> items.sortedByDescending { it.durationMs }
                PlaybackPrefsStore.SortOrder.SIZE_DESC -> items.sortedByDescending { it.sizeBytes }
            }
        }
    }
}
