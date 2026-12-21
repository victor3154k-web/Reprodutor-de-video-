package com.example

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Servidor HTTP local otimizado baseado apenas em java.net.ServerSocket (sem libs externas).
 * - Cache de metadados (MIME, tamanho, ETag) + um único FileChannel aberto por vídeo (pread).
 * - Buffer de 1 MB (1_048_576 bytes) com pool reutilizável.
 * - Cache LRU em memória escalado dinamicamente pela RAM do app para seeks instantâneos.
 * - Sem corte artificial em 4 MB nas requisições Range abertas.
 * - Connection: close para evitar head-of-line blocking durante seeks rápidos.
 */
internal class LocalHttpVideoServer(
    private val contentResolver: ContentResolver,
    private val scope: CoroutineScope
) {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var activeSession: VideoSession? = null

    @Volatile
    private var running: Boolean = false

    private val lock = Any()
    private val versionCounter = AtomicLong(0L)
    private val bufferPool = ArrayDeque<ByteBuffer>()
    private val poolLock = Any()

    private fun acquireBuffer(): ByteBuffer {
        synchronized(poolLock) {
            if (bufferPool.isNotEmpty()) return bufferPool.removeFirst()
        }
        return ByteBuffer.allocate(STREAM_BUFFER_SIZE)
    }

    private fun releaseBuffer(buffer: ByteBuffer) {
        synchronized(poolLock) {
            if (bufferPool.size < MAX_POOLED_BUFFERS) {
                bufferPool.addLast(buffer)
            }
        }
    }

    fun serveUri(uri: Uri): String {
        val currentSession = activeSession
        val session = if (currentSession != null && currentSession.uri == uri && !currentSession.isClosed()) {
            currentSession
        } else {
            val newSession = createSession(uri)
            val previous = synchronized(lock) {
                val old = activeSession
                activeSession = newSession
                old
            }
            previous?.requestClose()
            newSession
        }

        val socket = synchronized(lock) {
            val current = serverSocket
            if (current != null && !current.isClosed && running) {
                current
            } else {
                val created = ServerSocket(0, 50, InetAddress.getByName(LOOPBACK_HOST))
                serverSocket = created
                running = true
                startAcceptLoop(created)
                created
            }
        }
        return "http://$LOOPBACK_HOST:${socket.localPort}$VIDEO_PATH?v=${session.version}"
    }

    fun stop() {
        val sessionToClose: VideoSession?
        synchronized(lock) {
            running = false
            sessionToClose = activeSession
            activeSession = null
            runCatching { serverSocket?.close() }
            serverSocket = null
        }
        synchronized(poolLock) {
            bufferPool.clear()
        }
        sessionToClose?.requestClose()
    }

    private fun createSession(uri: Uri): VideoSession {
        val version = versionCounter.incrementAndGet()
        val mimeType = resolveMimeType(uri)
        val pfd = runCatching { contentResolver.openFileDescriptor(uri, "r") }
            .onFailure { error ->
                if (error is SecurityException) {
                    Log.e(TAG, "Sem permissão de leitura para $uri", error)
                } else {
                    Log.w(TAG, "Falha ao abrir FileDescriptor para $uri", error)
                }
            }
            .getOrNull()

        val totalLength = when {
            pfd != null && pfd.statSize >= 0L -> pfd.statSize
            else -> querySizeFallback(uri)
        }
        val fileStream = pfd?.let { FileInputStream(it.fileDescriptor) }
        val channel = fileStream?.channel
        val etag = "\"${uri.toString().hashCode().toUInt()}-$totalLength-$version\""

        return VideoSession(
            uri = uri,
            version = version,
            mimeType = mimeType,
            totalLength = totalLength,
            etag = etag,
            pfd = pfd,
            fileStream = fileStream,
            channel = channel
        )
    }

    private fun startAcceptLoop(socket: ServerSocket) {
        scope.launch(Dispatchers.IO) {
            while (isActive && running && !socket.isClosed) {
                val client = try {
                    socket.accept().apply {
                        tcpNoDelay = true
                        sendBufferSize = STREAM_BUFFER_SIZE
                        soTimeout = CLIENT_TIMEOUT_MS
                    }
                } catch (_: SocketException) {
                    break
                } catch (e: IOException) {
                    Log.w(TAG, "Erro ao aceitar conexão local", e)
                    break
                }

                launch(Dispatchers.IO) {
                    handleClient(client)
                }
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            try {
                val reader = BufferedReader(
                    InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)
                )
                val output = socket.getOutputStream()

                val requestLine = reader.readLine() ?: return
                if (requestLine.isEmpty()) return

                val requestParts = requestLine.split(" ")
                if (requestParts.size < 2) {
                    writeSimpleResponse(output, 400, "Bad Request", null)
                    return
                }

                val method = requestParts[0].uppercase(Locale.ROOT)
                val rawPath = requestParts[1].substringBefore('?')

                val headers = mutableMapOf<String, String>()
                var headerCount = 0
                while (headerCount < MAX_HEADERS) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val value = line.substring(colon + 1).trim()
                        headers[name] = value
                    }
                    headerCount++
                }

                if (method != "GET" && method != "HEAD") {
                    writeSimpleResponse(output, 405, "Method Not Allowed", null)
                    return
                }

                if (rawPath != VIDEO_PATH) {
                    writeSimpleResponse(output, 404, "Not Found", null)
                    return
                }

                val session = activeSession
                if (session == null || !session.acquire()) {
                    writeSimpleResponse(output, 404, "Not Found", null)
                    return
                }

                try {
                    serveVideo(
                        output = output,
                        session = session,
                        isHead = (method == "HEAD"),
                        rangeHeader = headers["range"],
                        ifRangeHeader = headers["if-range"]
                    )
                } finally {
                    session.release()
                }
            } catch (_: SocketException) {
                // Cancelamento esperado pelo Chrome durante seek
            } catch (e: IOException) {
                val message = e.message.orEmpty()
                if (!message.contains("Broken pipe", ignoreCase = true) &&
                    !message.contains("Connection reset", ignoreCase = true)
                ) {
                    Log.d(TAG, "Conexão encerrada durante streaming local: $message")
                }
            }
        }
    }

    private fun serveVideo(
        output: OutputStream,
        session: VideoSession,
        isHead: Boolean,
        rangeHeader: String?,
        ifRangeHeader: String?
    ) {
        val totalLength = session.totalLength
        val ifRangeMatches = ifRangeHeader.isNullOrBlank() || ifRangeHeader.trim() == session.etag

        if (rangeHeader.isNullOrBlank() || totalLength <= 0L || !ifRangeMatches) {
            val headerBuilder = StringBuilder()
                .append("HTTP/1.1 200 OK\r\n")
                .append("Content-Type: ").append(session.mimeType).append("\r\n")
                .append("Accept-Ranges: bytes\r\n")
                .append("ETag: ").append(session.etag).append("\r\n")
                .append("Cache-Control: private, max-age=3600\r\n")
                .append("Connection: close\r\n")
            if (totalLength > 0L) {
                headerBuilder.append("Content-Length: ").append(totalLength).append("\r\n")
            }
            headerBuilder.append("\r\n")

            output.write(headerBuilder.toString().toByteArray(StandardCharsets.US_ASCII))
            if (!isHead) {
                streamFromSession(session, output, startByte = 0L, bytesToRead = totalLength)
            }
            output.flush()
            return
        }

        val range = parseByteRange(rangeHeader, totalLength, MAX_OPEN_RANGE_CHUNK_BYTES)
        if (range == null) {
            writeSimpleResponse(
                output,
                416,
                "Range Not Satisfiable",
                mapOf(
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes */$totalLength",
                    "ETag" to session.etag
                )
            )
            return
        }

        val chunkLength = (range.end - range.start) + 1L
        val responseHeaders = StringBuilder()
            .append("HTTP/1.1 206 Partial Content\r\n")
            .append("Content-Type: ").append(session.mimeType).append("\r\n")
            .append("Accept-Ranges: bytes\r\n")
            .append("ETag: ").append(session.etag).append("\r\n")
            .append("Content-Range: bytes ").append(range.start).append('-').append(range.end)
            .append('/').append(totalLength).append("\r\n")
            .append("Content-Length: ").append(chunkLength).append("\r\n")
            .append("Cache-Control: private, max-age=3600\r\n")
            .append("Connection: close\r\n\r\n")

        output.write(responseHeaders.toString().toByteArray(StandardCharsets.US_ASCII))
        if (!isHead) {
            streamFromSession(session, output, startByte = range.start, bytesToRead = chunkLength)
        }
        output.flush()
    }

    private fun streamFromSession(
        session: VideoSession,
        output: OutputStream,
        startByte: Long,
        bytesToRead: Long
    ) {
        val channel = session.channel ?: return
        val buffer = acquireBuffer()
        val backingArray = buffer.array()
        var position = startByte
        var remaining = bytesToRead

        try {
            while (running && !session.isClosed()) {
                if (remaining == 0L) return

                val blockIndex = position / CACHE_BLOCK_SIZE
                val offsetInBlock = (position % CACHE_BLOCK_SIZE).toInt()

                val cached = session.getCachedBlock(blockIndex)
                if (cached != null && offsetInBlock < cached.size) {
                    val available = cached.size - offsetInBlock
                    val toWrite = if (remaining > 0L) {
                        minOf(available.toLong(), remaining).toInt()
                    } else {
                        available
                    }
                    output.write(cached, offsetInBlock, toWrite)
                    position += toWrite
                    if (remaining > 0L) remaining -= toWrite
                    continue
                }

                val readLimit = if (offsetInBlock == 0) {
                    if (remaining > 0L) {
                        minOf(STREAM_BUFFER_SIZE.toLong(), remaining).toInt()
                    } else {
                        STREAM_BUFFER_SIZE
                    }
                } else {
                    val untilNextBoundary = CACHE_BLOCK_SIZE - offsetInBlock
                    if (remaining > 0L) {
                        minOf(untilNextBoundary.toLong(), remaining).toInt()
                    } else {
                        untilNextBoundary
                    }
                }

                buffer.clear()
                buffer.limit(readLimit)

                val read = try {
                    channel.read(buffer, position)
                } catch (e: IOException) {
                    Log.w(TAG, "Falha em pread no byte $position", e)
                    return
                }

                if (read <= 0) return

                output.write(backingArray, 0, read)

                val isFullBlock = (offsetInBlock == 0 && read == CACHE_BLOCK_SIZE)
                val isTailBlock = (offsetInBlock == 0 && session.totalLength > 0L &&
                    position + read >= session.totalLength)
                if (isFullBlock || isTailBlock) {
                    session.putCachedBlock(blockIndex, backingArray.copyOf(read))
                }

                position += read
                if (remaining > 0L) remaining -= read
            }
        } finally {
            releaseBuffer(buffer)
        }
    }

    private fun writeSimpleResponse(
        output: OutputStream,
        status: Int,
        reason: String,
        extraHeaders: Map<String, String>?
    ) {
        val builder = StringBuilder()
            .append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            .append("Content-Length: 0\r\n")
            .append("Connection: close\r\n")
        extraHeaders?.forEach { (key, value) ->
            builder.append(key).append(": ").append(value).append("\r\n")
        }
        builder.append("\r\n")
        output.write(builder.toString().toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun resolveMimeType(uri: Uri): String {
        VideoSignatureDetector.detect(contentResolver, uri)?.mimeType?.let { return it }
        val type = runCatching { contentResolver.getType(uri) }.getOrNull()
        if (!type.isNullOrBlank() && type != "application/octet-stream") {
            return type
        }
        val extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
        val mapped = extension?.takeIf { it.isNotBlank() }?.let {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase(Locale.ROOT))
        }
        return if (!mapped.isNullOrBlank()) mapped else DEFAULT_MIME_TYPE
    }

    private fun querySizeFallback(uri: Uri): Long {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                        cursor.getLong(index)
                    } else {
                        -1L
                    }
                } ?: -1L
        }.getOrDefault(-1L)
    }

    private class VideoSession(
        val uri: Uri,
        val version: Long,
        val mimeType: String,
        val totalLength: Long,
        val etag: String,
        private val pfd: android.os.ParcelFileDescriptor?,
        private val fileStream: FileInputStream?,
        val channel: FileChannel?
    ) {
        private val closeRequested = AtomicBoolean(false)
        private val resourcesClosed = AtomicBoolean(false)
        private val activeReaders = AtomicInteger(0)

        private val maxCacheBlocks: Int = run {
            val maxHeapMb = (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt()
            (maxHeapMb / 4).coerceAtLeast(16)
        }
        private val cacheLock = Any()
        private val blockCache = object : LinkedHashMap<Long, ByteArray>(maxCacheBlocks + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean {
                return size > maxCacheBlocks
            }
        }

        fun getCachedBlock(blockIndex: Long): ByteArray? = synchronized(cacheLock) {
            blockCache[blockIndex]
        }

        fun putCachedBlock(blockIndex: Long, data: ByteArray) {
            if (closeRequested.get()) return
            synchronized(cacheLock) {
                blockCache[blockIndex] = data
            }
        }

        fun isClosed(): Boolean = closeRequested.get()

        fun acquire(): Boolean {
            if (closeRequested.get()) return false
            activeReaders.incrementAndGet()
            if (closeRequested.get()) {
                release()
                return false
            }
            return true
        }

        fun release() {
            if (activeReaders.decrementAndGet() == 0 && closeRequested.get()) {
                closeResourcesOnce()
            }
        }

        fun requestClose() {
            closeRequested.set(true)
            synchronized(cacheLock) {
                blockCache.clear()
            }
            if (activeReaders.get() == 0) {
                closeResourcesOnce()
            }
        }

        private fun closeResourcesOnce() {
            if (resourcesClosed.compareAndSet(false, true)) {
                runCatching { fileStream?.close() }
                runCatching { pfd?.close() }
            }
        }
    }

    companion object {
        private const val TAG = "LocalHttpVideoServer"
        private const val LOOPBACK_HOST = "127.0.0.1"
        private const val VIDEO_PATH = "/video"
        private const val DEFAULT_MIME_TYPE = "video/mp4"
        private const val STREAM_BUFFER_SIZE = 1_048_576
        private const val CACHE_BLOCK_SIZE = 1_048_576
        private const val MAX_POOLED_BUFFERS = 16
        private const val MAX_OPEN_RANGE_CHUNK_BYTES = Long.MAX_VALUE
        private const val CLIENT_TIMEOUT_MS = 30_000
        private const val MAX_HEADERS = 512

        internal data class ByteRange(val start: Long, val end: Long)

        internal fun parseByteRange(
            rangeHeader: String,
            totalLength: Long,
            maxOpenRangeBytes: Long = Long.MAX_VALUE
        ): ByteRange? {
            if (totalLength <= 0L) return null
            val trimmed = rangeHeader.trim()
            if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null

            val spec = trimmed.substringAfter("=").trim()
            if (spec.contains(",") || !spec.contains("-")) return null

            val parts = spec.split("-", limit = 2)
            val startText = parts[0].trim()
            val endText = parts[1].trim()

            return try {
                when {
                    startText.isEmpty() && endText.isNotEmpty() -> {
                        val suffix = endText.toLong()
                        if (suffix <= 0L) return null
                        ByteRange((totalLength - suffix).coerceAtLeast(0L), totalLength - 1L)
                    }
                    startText.isNotEmpty() && endText.isEmpty() -> {
                        val start = startText.toLong()
                        if (start < 0L || start >= totalLength) return null
                        val maxEnd = if (maxOpenRangeBytes > 0L && maxOpenRangeBytes < Long.MAX_VALUE) {
                            (start + maxOpenRangeBytes - 1L).coerceAtMost(totalLength - 1L)
                        } else {
                            totalLength - 1L
                        }
                        ByteRange(start, maxEnd)
                    }
                    startText.isNotEmpty() && endText.isNotEmpty() -> {
                        val start = startText.toLong()
                        val end = endText.toLong()
                        if (start < 0L || end < start || start >= totalLength) return null
                        ByteRange(start, end.coerceAtMost(totalLength - 1L))
                    }
                    else -> null
                }
            } catch (_: NumberFormatException) {
                null
            }
        }
    }
}

internal class BoundedRangeInputStream(
    private val delegate: InputStream,
    maxBytes: Long,
    private val extraCloseable: Closeable? = null
) : InputStream() {

    private var remaining: Long = maxBytes

    override fun read(): Int {
        if (remaining == 0L) return -1
        val b = delegate.read()
        if (b != -1 && remaining > 0L) remaining--
        return b
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return -1
        val allowed = if (remaining > 0L) minOf(length.toLong(), remaining).toInt() else length
        val readCount = delegate.read(buffer, offset, allowed)
        if (readCount > 0 && remaining > 0L) remaining -= readCount
        return readCount
    }

    override fun close() {
        var firstError: Throwable? = null
        try {
            delegate.close()
        } catch (t: Throwable) {
            firstError = t
        }
        try {
            extraCloseable?.close()
        } catch (t: Throwable) {
            if (firstError == null) firstError = t
        }
        if (firstError != null) throw firstError
    }
}
