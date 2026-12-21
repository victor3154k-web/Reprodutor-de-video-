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
        val isDisguisedBinary: Boolean = false
    )

    private val thumbCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024L) / 10L).toInt().coerceIn(4 * 1024, 32 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    suspend fun loadVideos(hasAllFilesAccess: Boolean): List<VideoItem> = withContext(Dispatchers.IO) {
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
                    if (!rawPath.isNullOrBlank()) {
                        byPath[rawPath] = item
                    }
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Consulta MediaStore falhou", err)
        }

        // 2. Complemento rápido em pastas comuns quando há acesso total (captura vídeos com extensão alterada)
        if (hasAllFilesAccess) {
            val root = Environment.getExternalStorageDirectory()
            val scanDirs = listOf(
                File(root, "Movies"),
                File(root, "Download"),
                File(root, "DCIM/Camera")
            )
            scanDirs.forEach { dir ->
                if (!dir.exists() || !dir.isDirectory) return@forEach
                val files = runCatching { dir.listFiles() }.getOrNull() ?: return@forEach
                for (file in files) {
                    if (!file.isFile || file.length() <= 0L) continue
                    if (byPath.containsKey(file.absolutePath)) continue
                    val detected = VideoSignatureDetector.detect(file) ?: continue
                    val disguised = VideoSignatureDetector.isDisguisedExtension(file.name)
                    val uri = Uri.fromFile(file)
                    val item = VideoItem(
                        uri = uri,
                        displayName = file.name,
                        mimeType = detected.mimeType,
                        durationMs = 0L,
                        sizeBytes = file.length(),
                        dateAddedSec = file.lastModified() / 1000L,
                        width = 0,
                        height = 0,
                        folderPath = dir.absolutePath,
                        folderName = dir.name,
                        isDisguisedBinary = disguised
                    )
                    byPath[file.absolutePath] = item
                    byUri[uri.toString()] = item
                }
            }
        }

        byUri.values.toList()
    }

    suspend fun loadThumbnail(uri: Uri, targetWidth: Int = 360, targetHeight: Int = 202): Bitmap? {
        val key = uri.toString()
        thumbCache.get(key)?.let { return it }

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
                    else -> {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(context, uri)
                            retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        } finally {
                            runCatching { retriever.release() }
                        }
                    }
                }
            }.getOrNull()

            if (bitmap != null) {
                thumbCache.put(key, bitmap)
            }
            bitmap
        }
    }

    companion object {
        private const val TAG = "VideoLibraryRepo"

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
