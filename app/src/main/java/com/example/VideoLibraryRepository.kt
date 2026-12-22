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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
    // Cache negativo com TTL curto para evitar "envenenamento" permanente quando vários decoders disputam hardware
    private val failedThumbKeys: ConcurrentHashMap<String, Long> = ConcurrentHashMap()
    private val frameDecodeSemaphore = Semaphore(MAX_CONCURRENT_FRAME_DECODES)
    private var lastLoadedItems: List<VideoItem> = emptyList()
    private var lastLoadTimestampMs: Long = 0L
    private var lastLoadHadAllFiles: Boolean = false

    suspend fun loadVideos(
        hasAllFilesAccess: Boolean,
        force: Boolean = false,
        onPreliminaryResults: ((List<VideoItem>) -> Unit)? = null
    ): List<VideoItem> =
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

            // 1. Consulta rápida ao MediaStore.Video.Media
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
                        val disguised = VideoSignatureDetector.isDisguisedExtension(name)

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
                            folderName = folderName,
                            isDisguisedBinary = disguised,
                            detectedFormatLabel = if (disguised) inferFormatLabelFromMime(mime) else null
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

            if (onPreliminaryResults != null && byUri.isNotEmpty()) {
                onPreliminaryResults(deduplicateVideos(byUri.values.toList()))
            }

            // 2. Descoberta binária de vídeos renomeados ou sem extensão:
            //    - Com acesso total: varredura recursiva BFS em todas as pastas acessíveis do armazenamento.
            //    - Sem acesso total: sondagem leve em MediaStore.Files (útil no Android 7–10 e arquivos acessíveis).
            if (hasAllFilesAccess) {
                val root = Environment.getExternalStorageDirectory()
                val priorityRoots = listOf(
                    File(root, "Download"),
                    File(root, "Movies"),
                    File(root, "DCIM"),
                    File(root, "Pictures"),
                    File(root, "Documents"),
                    File(root, "Videos"),
                    File(root, "Video"),
                    File(root, "Android/media"),
                    root
                )
                val discovered = scanRootsForBinaryVideos(
                    roots = priorityRoots,
                    existingPaths = byPath.keys,
                    metadataLookup = { uri, sizeBytes, dateSec ->
                        metadataCache.get(metadataCacheKey(uri, sizeBytes, dateSec))
                    }
                )
                for (item in discovered) {
                    val uriKey = item.uri.toString()
                    val normalized = normalizePath(item.uri.path)
                    if (!byUri.containsKey(uriKey) && (normalized == null || !byPath.containsKey(normalized))) {
                        byUri[uriKey] = item
                        if (normalized != null) byPath[normalized] = item
                    }
                }
            } else {
                probeMediaStoreFilesForBinaryVideos(byPath, byUri)
            }

            val result = deduplicateVideos(byUri.values.toList())
            lastLoadedItems = result
            lastLoadTimestampMs = System.currentTimeMillis()
            lastLoadHadAllFiles = hasAllFilesAccess
            result
        }

    private fun probeMediaStoreFilesForBinaryVideos(
        byPath: MutableMap<String, VideoItem>,
        byUri: MutableMap<String, VideoItem>
    ) {
        runCatching {
            val filesUri = MediaStore.Files.getContentUri("external") ?: return
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.MIME_TYPE,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_ADDED,
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.MEDIA_TYPE
            )
            val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ? AND ${MediaStore.Files.FileColumns.SIZE} >= ?"
            val selectionArgs = arrayOf(
                MediaStore.Files.FileColumns.MEDIA_TYPE_NONE.toString(),
                MIN_BINARY_VIDEO_BYTES.toString()
            )
            var probed = 0
            context.contentResolver.query(
                filesUri,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val dateCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED)
                val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)

                while (cursor.moveToNext() && probed < MAX_MEDIASTORE_FILES_PROBE) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(filesUri, id)
                    val rawPath = if (dataCol >= 0 && !cursor.isNull(dataCol)) cursor.getString(dataCol) else null
                    val normalized = normalizePath(rawPath)
                    if (byUri.containsKey(uri.toString()) || (normalized != null && byPath.containsKey(normalized))) {
                        continue
                    }
                    val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
                    if (size < MIN_BINARY_VIDEO_BYTES) continue
                    probed++
                    val detected = runCatching { VideoSignatureDetector.detect(context.contentResolver, uri) }
                        .getOrNull() ?: continue
                    val name = (if (nameCol >= 0 && !cursor.isNull(nameCol)) cursor.getString(nameCol) else null)
                        ?.takeIf { it.isNotBlank() }
                        ?: rawPath?.substringAfterLast('/')
                        ?: "Vídeo $id"
                    val date = if (dateCol >= 0 && !cursor.isNull(dateCol)) cursor.getLong(dateCol) else 0L
                    val folderPath = rawPath?.substringBeforeLast('/', "") ?: ""
                    val folderName = folderPath.substringAfterLast('/').ifBlank { "Arquivos" }
                    val cachedMeta = metadataCache.get(metadataCacheKey(uri, size, date))
                    val item = VideoItem(
                        uri = uri,
                        displayName = name,
                        mimeType = detected.mimeType,
                        durationMs = cachedMeta?.durationMs ?: 0L,
                        sizeBytes = size,
                        dateAddedSec = date,
                        width = cachedMeta?.width ?: 0,
                        height = cachedMeta?.height ?: 0,
                        folderPath = folderPath,
                        folderName = folderName,
                        isDisguisedBinary = VideoSignatureDetector.isDisguisedExtension(name),
                        detectedFormatLabel = detected.formatLabel
                    )
                    byUri[uri.toString()] = item
                    if (normalized != null) byPath[normalized] = item
                }
            }
        }.onFailure {
            Log.d(TAG, "Sondagem MediaStore.Files indisponível")
        }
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
        return withRetrieverDataSource(uri) { retriever ->
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            if (dur > 0L || (w > 0 && h > 0)) VideoMetadata(dur, w, h) else null
        }
    }

    /**
     * Mantém o FileDescriptor (`FileInputStream` / `ParcelFileDescriptor`) aberto durante toda a
     * operação no [MediaMetadataRetriever] e informa o tamanho real do arquivo quando disponível —
     * essencial para vídeos grandes (2K/4K) ou renomeados/sem extensão (ex.: `clipe.shhshs`).
     */
    private fun <T> withRetrieverDataSource(
        uri: Uri,
        block: (MediaMetadataRetriever) -> T?
    ): T? {
        val retriever = MediaMetadataRetriever()
        return try {
            when (uri.scheme?.lowercase(Locale.ROOT)) {
                "file" -> {
                    val path = uri.path ?: return null
                    val file = File(path)
                    if (!file.isFile || !file.canRead() || file.length() <= 0L) return null
                    val viaFd = runCatching {
                        FileInputStream(file).use { fis ->
                            runCatching {
                                retriever.setDataSource(fis.fd, 0L, file.length())
                            }.recoverCatching {
                                retriever.setDataSource(fis.fd)
                            }.getOrThrow()
                            block(retriever)
                        }
                    }.getOrNull()
                    viaFd ?: runCatching {
                        retriever.setDataSource(path)
                        block(retriever)
                    }.getOrNull()
                }
                "content" -> {
                    val viaPfd = runCatching {
                        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            val statSize = pfd.statSize
                            runCatching {
                                if (statSize > 0L) {
                                    retriever.setDataSource(pfd.fileDescriptor, 0L, statSize)
                                } else {
                                    retriever.setDataSource(pfd.fileDescriptor)
                                }
                            }.recoverCatching {
                                retriever.setDataSource(pfd.fileDescriptor)
                            }.getOrThrow()
                            block(retriever)
                        }
                    }.getOrNull()
                    viaPfd ?: runCatching {
                        retriever.setDataSource(context, uri)
                        block(retriever)
                    }.getOrNull()
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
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

    fun hasCachedThumbnailFailure(uri: Uri): Boolean {
        val ts = failedThumbKeys[uri.toString()] ?: return false
        return if ((System.currentTimeMillis() - ts) < FAILED_THUMB_TTL_MS) {
            true
        } else {
            failedThumbKeys.remove(uri.toString())
            false
        }
    }

    suspend fun loadThumbnail(
        uri: Uri,
        targetWidth: Int = 360,
        targetHeight: Int = 202,
        hintDurationMs: Long = 0L
    ): Bitmap? {
        val key = uri.toString()
        thumbCache.get(key)?.let { return it }
        if (hasCachedThumbnailFailure(uri)) return null

        val safeW = targetWidth.coerceAtLeast(1)
        val safeH = targetHeight.coerceAtLeast(1)
        val isDisguisedName = VideoSignatureDetector.isDisguisedExtension(uri.lastPathSegment.orEmpty())

        return withContext(Dispatchers.IO) {
            // 1. Caminho rápido do sistema (apenas para content:// ou file:// com extensão padrão)
            val systemThumb = runCatching {
                when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == "content" -> {
                        context.contentResolver.loadThumbnail(uri, Size(safeW, safeH), null)
                    }
                    !isDisguisedName && uri.scheme == "file" && uri.path != null -> {
                        val file = File(uri.path!!)
                        if (!file.isFile || !file.canRead()) null
                        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ThumbnailUtils.createVideoThumbnail(file, Size(safeW, safeH), null)
                        } else {
                            @Suppress("DEPRECATION")
                            ThumbnailUtils.createVideoThumbnail(
                                file.absolutePath,
                                MediaStore.Images.Thumbnails.MINI_KIND
                            )
                        }
                    }
                    else -> null
                }
            }.getOrNull()

            if (systemThumb != null) {
                val scaled = scaleDownAndRecycleIfNeeded(systemThumb, safeW, safeH)
                failedThumbKeys.remove(key)
                thumbCache.put(key, scaled)
                return@withContext scaled
            }

            // 2 & 3. Decodificação controlada por semáforo para não esgotar codecs de hardware/RAM em vídeos 2K/4K
            val decoded = frameDecodeSemaphore.withPermit {
                thumbCache.get(key)?.let { return@withPermit it }

                // 2. MediaMetadataRetriever via FD com getScaledFrameAtTime + múltiplos timestamps/índice 0
                val viaRetriever = extractFrameWithRetriever(uri, safeW, safeH, hintDurationMs)
                if (viaRetriever != null) {
                    return@withPermit viaRetriever
                }

                // 3. Fallback por software (MediaExtractor + MediaCodec SW c2.android.*/OMX.google.*) via FD
                SoftwareFrameDecoder.extractThumbnail(
                    context = context,
                    uri = uri,
                    targetWidth = safeW,
                    targetHeight = safeH,
                    hintDurationMs = hintDurationMs
                )
            }

            if (decoded != null) {
                failedThumbKeys.remove(key)
                thumbCache.put(key, decoded)
            } else {
                if (failedThumbKeys.size > MAX_FAILED_THUMB_CACHE) failedThumbKeys.clear()
                failedThumbKeys[key] = System.currentTimeMillis()
                Log.d(TAG, "Miniatura indisponível após fallbacks")
            }
            decoded
        }
    }

    private fun extractFrameWithRetriever(
        uri: Uri,
        targetWidth: Int,
        targetHeight: Int,
        hintDurationMs: Long
    ): Bitmap? {
        return withRetrieverDataSource(uri) { retriever ->
            val durationMs = if (hintDurationMs > 0L) {
                hintDurationMs
            } else {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            }
            val srcW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val srcH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val (scaledW, scaledH) = if (srcW > 0 && srcH > 0) {
                SoftwareFrameDecoder.computeTargetDimensions(srcW, srcH, targetWidth * 2, targetHeight * 2)
            } else {
                (targetWidth * 2) to (targetHeight * 2)
            }

            val timestampsUs = buildList {
                if (durationMs > 2_000L) {
                    add(1_000_000L)
                    add(0L)
                    add(((durationMs / 4L) * 1_000L).coerceAtMost(20_000_000L))
                } else {
                    add(0L)
                }
            }.distinct()

            for (timeUs in timestampsUs) {
                val scaled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    runCatching {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            scaledW,
                            scaledH
                        )
                    }.getOrNull()
                } else null
                if (scaled != null) {
                    return@withRetrieverDataSource scaleDownAndRecycleIfNeeded(scaled, targetWidth, targetHeight)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val firstFrame = runCatching { retriever.getFrameAtIndex(0) }.getOrNull()
                if (firstFrame != null) {
                    return@withRetrieverDataSource scaleDownAndRecycleIfNeeded(firstFrame, targetWidth, targetHeight)
                }
            }

            for (timeUs in timestampsUs) {
                val rawFrame = runCatching {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull() ?: runCatching {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
                }.getOrNull()
                if (rawFrame != null) {
                    return@withRetrieverDataSource scaleDownAndRecycleIfNeeded(rawFrame, targetWidth, targetHeight)
                }
            }
            null
        }
    }

    private fun scaleDownAndRecycleIfNeeded(source: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
        val maxW = (targetWidth * 2).coerceAtLeast(1)
        val maxH = (targetHeight * 2).coerceAtLeast(1)
        if (source.width <= maxW && source.height <= maxH) return source
        val (outW, outH) = SoftwareFrameDecoder.computeTargetDimensions(
            source.width,
            source.height,
            targetWidth,
            targetHeight
        )
        val scaled = runCatching {
            Bitmap.createScaledBitmap(source, outW, outH, true)
        }.getOrNull() ?: return source
        if (scaled !== source) {
            source.recycle()
        }
        return scaled
    }

    companion object {
        private const val TAG = "VideoLibraryRepo"
        private const val SCAN_CACHE_TTL_MS = 20_000L
        private const val MAX_METADATA_ENRICH_PER_PASS = 80
        private const val MAX_CONCURRENT_FRAME_DECODES = 2
        internal const val FAILED_THUMB_TTL_MS = 15_000L
        internal const val MAX_BINARY_SCAN_FILES = 6_000
        internal const val MAX_BINARY_SCAN_DEPTH = 6
        internal const val MAX_BINARY_SCAN_TIME_MS = 10_000L
        private const val MAX_MEDIASTORE_FILES_PROBE = 400
        internal const val MIN_BINARY_VIDEO_BYTES = 16L
        private const val MAX_FAILED_THUMB_CACHE = 300

        private val SKIP_DIR_NAMES = setOf(
            ".thumbnails",
            ".trash",
            ".trashes",
            "lost.dir",
            ".cache"
        )

        /**
         * Varre recursivamente (BFS) os diretórios informados identificando vídeos por magic bytes,
         * incluindo arquivos renomeados (ex.: `.shhshs`, `.nshsh`) ou sem extensão, sem renomeá-los
         * e sem ler o arquivo inteiro (lê apenas os primeiros 512 bytes de cada arquivo não indexado).
         */
        internal fun scanRootsForBinaryVideos(
            roots: List<File>,
            existingPaths: Set<String> = emptySet(),
            maxFiles: Int = MAX_BINARY_SCAN_FILES,
            maxDepth: Int = MAX_BINARY_SCAN_DEPTH,
            maxDurationMs: Long = MAX_BINARY_SCAN_TIME_MS,
            metadataLookup: ((Uri, Long, Long) -> VideoMetadata?)? = null
        ): List<VideoItem> {
            val found = mutableListOf<VideoItem>()
            val queue = ArrayDeque<Pair<File, Int>>()
            val queuedDirs = HashSet<String>()
            val scannedFilesSet = HashSet<String>()
            var scannedFilesCount = 0
            val deadlineMs = System.currentTimeMillis() + maxDurationMs

            for (root in roots) {
                if (!root.exists() || !root.isDirectory || !root.canRead()) continue
                val normDir = normalizePath(root.absolutePath) ?: continue
                if (queuedDirs.add(normDir)) {
                    queue.addLast(root to 0)
                }
            }

            while (queue.isNotEmpty() && scannedFilesCount < maxFiles) {
                if (System.currentTimeMillis() >= deadlineMs) break
                val (dir, depth) = queue.removeFirst()
                val children = runCatching { dir.listFiles() }.getOrNull() ?: continue

                // Ordena arquivos antes de subpastas para manter cobertura justa em cada nível
                val subDirs = mutableListOf<File>()
                for (child in children) {
                    if (scannedFilesCount >= maxFiles || System.currentTimeMillis() >= deadlineMs) break
                    if (child.isDirectory) {
                        if (depth >= maxDepth) continue
                        val childName = child.name.lowercase(Locale.ROOT)
                        if (childName in SKIP_DIR_NAMES) continue
                        if (isRestrictedAndroidSubdir(child)) continue
                        if (!child.canRead()) continue
                        val normSub = normalizePath(child.absolutePath) ?: continue
                        if (queuedDirs.add(normSub)) {
                            subDirs.add(child)
                        }
                    } else if (child.isFile && child.canRead()) {
                        val size = child.length()
                        if (size < MIN_BINARY_VIDEO_BYTES) continue
                        val normFile = normalizePath(child.absolutePath) ?: continue
                        if (normFile in existingPaths || !scannedFilesSet.add(normFile)) continue
                        scannedFilesCount++
                        val detected = runCatching { VideoSignatureDetector.detect(child) }
                            .onFailure { Log.d(TAG, "Falha ao ler cabeçalho binário de arquivo") }
                            .getOrNull() ?: continue
                        val disguised = VideoSignatureDetector.isDisguisedExtension(child.name)
                        val uri = Uri.fromFile(child)
                        val dateSec = child.lastModified() / 1000L
                        val cachedMeta = metadataLookup?.invoke(uri, size, dateSec)
                        found.add(
                            VideoItem(
                                uri = uri,
                                displayName = child.name,
                                mimeType = detected.mimeType,
                                durationMs = cachedMeta?.durationMs ?: 0L,
                                sizeBytes = size,
                                dateAddedSec = dateSec,
                                width = cachedMeta?.width ?: 0,
                                height = cachedMeta?.height ?: 0,
                                folderPath = dir.absolutePath,
                                folderName = dir.name.ifBlank { "Arquivos" },
                                isDisguisedBinary = disguised,
                                detectedFormatLabel = detected.formatLabel
                            )
                        )
                    }
                }
                for (sub in subDirs) {
                    queue.addLast(sub to (depth + 1))
                }
            }
            return found
        }

        private fun isRestrictedAndroidSubdir(dir: File): Boolean {
            val lowerPath = dir.absolutePath.replace('\\', '/').lowercase(Locale.ROOT)
            return lowerPath.endsWith("/android/data") ||
                lowerPath.endsWith("/android/obb") ||
                lowerPath.contains("/android/data/") ||
                lowerPath.contains("/android/obb/")
        }

        private fun inferFormatLabelFromMime(mimeType: String?): String? {
            return when (mimeType?.lowercase(Locale.ROOT)) {
                "video/mp4" -> "MP4"
                "video/x-matroska" -> "MKV"
                "video/webm" -> "WebM"
                "video/quicktime" -> "MOV"
                "video/x-msvideo" -> "AVI"
                "video/3gpp" -> "3GP"
                "video/x-flv" -> "FLV"
                "video/mp2t" -> "MPEG-TS"
                "video/mpeg" -> "MPEG-PS"
                "video/x-ms-wmv" -> "WMV"
                "video/ogg" -> "OGV"
                else -> null
            }
        }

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
