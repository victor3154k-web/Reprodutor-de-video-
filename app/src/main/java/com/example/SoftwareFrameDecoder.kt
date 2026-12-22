package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * Fallback de extração de miniatura por software (`MediaExtractor` + `MediaCodec` `c2.android.*` /
 * `OMX.google.*`) via `FileDescriptor`, sem depender da extensão do arquivo e sem exigir um
 * decodificador de hardware disponível.
 *
 * Útil especialmente quando vídeos de alta qualidade (2K/4K/60fps, 10-bit, AV1, HEVC) ou
 * arquivos renomeados (`.shhshs`, `.nshsh`, sem extensão) falham em `ThumbnailUtils` /
 * `MediaMetadataRetriever` por `NO_EXCEEDS_CAPABILITIES` ou limite de instâncias de hardware.
 *
 * Realiza subamostragem direta durante a conversão YUV -> ARGB_8888, evitando alocar bitmaps
 * 2K/4K inteiros em memória.
 */
internal object SoftwareFrameDecoder {

    private const val TAG = "SoftwareFrameDecoder"
    private const val MAX_INPUT_PACKETS = 18
    private const val DEQUEUE_TIMEOUT_US = 15_000L
    private const val MAX_DECODE_WALL_MS = 1_800L

    fun extractThumbnail(
        context: Context,
        uri: Uri,
        targetWidth: Int,
        targetHeight: Int,
        hintDurationMs: Long = 0L
    ): Bitmap? {
        val safeW = targetWidth.coerceAtLeast(1)
        val safeH = targetHeight.coerceAtLeast(1)

        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "file" -> {
                val path = uri.path ?: return null
                val file = File(path)
                if (!file.isFile || !file.canRead() || file.length() <= 0L) return null
                runCatching {
                    FileInputStream(file).use { fis ->
                        decodeFromExtractor(safeW, safeH, hintDurationMs) { extractor ->
                            extractor.setDataSource(fis.fd, 0L, file.length())
                        }
                    }
                }.getOrNull()
            }
            "content" -> runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    val len = pfd.statSize
                    decodeFromExtractor(safeW, safeH, hintDurationMs) { extractor ->
                        if (len > 0L) {
                            extractor.setDataSource(pfd.fileDescriptor, 0L, len)
                        } else {
                            extractor.setDataSource(pfd.fileDescriptor)
                        }
                    }
                }
            }.getOrNull()
            else -> null
        }
    }

    private fun decodeFromExtractor(
        targetWidth: Int,
        targetHeight: Int,
        hintDurationMs: Long,
        attach: (MediaExtractor) -> Unit
    ): Bitmap? {
        val extractor = MediaExtractor()
        try {
            attach(extractor)
            val videoTrackIndex = findVideoTrackIndex(extractor)
            if (videoTrackIndex < 0) return null

            val format = extractor.getTrackFormat(videoTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                runCatching { format.getInteger(MediaFormat.KEY_ROTATION) }.getOrDefault(0)
            } else 0

            val durationUs = when {
                format.containsKey(MediaFormat.KEY_DURATION) ->
                    runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
                hintDurationMs > 0L -> hintDurationMs * 1_000L
                else -> 0L
            }

            extractor.selectTrack(videoTrackIndex)

            val candidateDecoders = findSoftwareDecoderNames(mime)
            if (candidateDecoders.isEmpty()) return null

            val seekTimesUs = buildSeekTimestampsUs(durationUs)
            val relaxedFormat = relaxFormatForSoftware(format)

            for (decoderName in candidateDecoders) {
                for (seekUs in seekTimesUs) {
                    val bmp = tryDecodeOneFrame(
                        extractor = extractor,
                        decoderName = decoderName,
                        format = relaxedFormat,
                        seekUs = seekUs,
                        targetWidth = targetWidth,
                        targetHeight = targetHeight,
                        rotationDegrees = rotation
                    )
                    if (bmp != null) return bmp
                }
            }
            return null
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun findVideoTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = runCatching { extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) }.getOrNull()
            if (mime != null && mime.startsWith("video/", ignoreCase = true)) {
                return i
            }
        }
        return -1
    }

    internal fun buildSeekTimestampsUs(durationUs: Long): List<Long> {
        val times = mutableListOf<Long>()
        if (durationUs > 2_000_000L) {
            times.add(1_000_000L)
            times.add(0L)
            times.add((durationUs / 4L).coerceAtMost(15_000_000L))
        } else {
            times.add(0L)
        }
        return times.distinct()
    }

    private fun relaxFormatForSoftware(source: MediaFormat): MediaFormat {
        // Remove restrições de taxa de operação/prioridade que causam falha em 2K/4K 60fps
        runCatching { source.setInteger(MediaFormat.KEY_OPERATING_RATE, 0) }
        runCatching { source.setInteger(MediaFormat.KEY_PRIORITY, 1) }
        runCatching {
            source.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
        }
        return source
    }

    private fun findSoftwareDecoderNames(mime: String): List<String> {
        val list = runCatching { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos }.getOrNull()
            ?: return emptyList()
        return list.filter { info ->
            !info.isEncoder &&
                isSoftwareCodec(info) &&
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }.sortedBy { info ->
            val lower = info.name.lowercase(Locale.ROOT)
            when {
                lower.startsWith("c2.android.") -> 0
                lower.startsWith("omx.google.") -> 1
                else -> 2
            }
        }.map { it.name }
    }

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (info.isSoftwareOnly) return true
            if (info.isHardwareAccelerated) return false
        }
        val lower = info.name.lowercase(Locale.ROOT)
        return lower.startsWith("c2.android.") ||
            lower.startsWith("omx.google.") ||
            lower.contains(".sw.") ||
            lower.contains(".google.")
    }

    private fun tryDecodeOneFrame(
        extractor: MediaExtractor,
        decoderName: String,
        format: MediaFormat,
        seekUs: Long,
        targetWidth: Int,
        targetHeight: Int,
        rotationDegrees: Int
    ): Bitmap? {
        var codec: MediaCodec? = null
        return try {
            extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            codec = MediaCodec.createByCodecName(decoderName)
            codec.configure(format, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var packetsSent = 0
            val deadlineMs = System.currentTimeMillis() + MAX_DECODE_WALL_MS

            while (System.currentTimeMillis() < deadlineMs) {
                if (!inputDone && packetsSent < MAX_INPUT_PACKETS) {
                    val inIdx = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val sampleTime = extractor.sampleTime.coerceAtLeast(0L)
                                val flags = extractor.sampleFlags
                                codec.queueInputBuffer(inIdx, 0, sampleSize, sampleTime, flags)
                                extractor.advance()
                                packetsSent++
                            }
                        }
                    }
                } else if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inIdx >= 0) {
                        codec.queueInputBuffer(
                            inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        inputDone = true
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
                if (outIdx >= 0) {
                    val bitmap = if (bufferInfo.size > 0) {
                        runCatching {
                            val image = codec.getOutputImage(outIdx)
                            if (image != null) {
                                try {
                                    imageToScaledBitmap(image, targetWidth, targetHeight)
                                } finally {
                                    image.close()
                                }
                            } else null
                        }.getOrNull()
                    } else null
                    codec.releaseOutputBuffer(outIdx, false)
                    if (bitmap != null) {
                        return applyRotationIfNeeded(bitmap, rotationDegrees)
                    }
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                    // Continua até o prazo se ainda estiver drenando
                    continue
                }
            }
            null
        } catch (e: Exception) {
            Log.d(TAG, "Decodificação SW ($decoderName) falhou: ${e.javaClass.simpleName}")
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    private fun imageToScaledBitmap(image: Image, maxW: Int, maxH: Int): Bitmap? {
        val planes = image.planes
        if (planes.size < 3) return null
        val crop = image.cropRect
        val srcW = crop.width().takeIf { it > 0 } ?: image.width
        val srcH = crop.height().takeIf { it > 0 } ?: image.height
        if (srcW <= 0 || srcH <= 0) return null

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        return convertYuv420PlanesToScaledBitmap(
            srcWidth = srcW,
            srcHeight = srcH,
            cropLeft = crop.left.coerceAtLeast(0),
            cropTop = crop.top.coerceAtLeast(0),
            targetMaxWidth = maxW,
            targetMaxHeight = maxH,
            yBuffer = yPlane.buffer.duplicate().apply { rewind() },
            yRowStride = yPlane.rowStride,
            yPixelStride = yPlane.pixelStride,
            uBuffer = uPlane.buffer.duplicate().apply { rewind() },
            uRowStride = uPlane.rowStride,
            uPixelStride = uPlane.pixelStride,
            vBuffer = vPlane.buffer.duplicate().apply { rewind() },
            vRowStride = vPlane.rowStride,
            vPixelStride = vPlane.pixelStride
        )
    }

    internal fun computeTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        maxWidth: Int,
        maxHeight: Int
    ): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0) return 1 to 1
        val scale = minOf(
            maxWidth.coerceAtLeast(1).toFloat() / srcWidth.toFloat(),
            maxHeight.coerceAtLeast(1).toFloat() / srcHeight.toFloat(),
            1f
        )
        val outW = (srcWidth * scale).toInt().coerceAtLeast(1)
        val outH = (srcHeight * scale).toInt().coerceAtLeast(1)
        return outW to outH
    }

    internal fun convertYuv420PlanesToScaledBitmap(
        srcWidth: Int,
        srcHeight: Int,
        cropLeft: Int,
        cropTop: Int,
        targetMaxWidth: Int,
        targetMaxHeight: Int,
        yBuffer: java.nio.ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uBuffer: java.nio.ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        vBuffer: java.nio.ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int
    ): Bitmap {
        val (outW, outH) = computeTargetDimensions(srcWidth, srcHeight, targetMaxWidth, targetMaxHeight)
        val pixels = IntArray(outW * outH)
        val yLimit = yBuffer.limit()
        val uLimit = uBuffer.limit()
        val vLimit = vBuffer.limit()

        for (dy in 0 until outH) {
            val sy = cropTop + ((dy.toLong() * srcHeight) / outH).toInt().coerceIn(0, srcHeight - 1)
            val cy = sy shr 1
            val yRowOffset = sy * yRowStride
            val uRowOffset = cy * uRowStride
            val vRowOffset = cy * vRowStride
            val dstRowOffset = dy * outW

            for (dx in 0 until outW) {
                val sx = cropLeft + ((dx.toLong() * srcWidth) / outW).toInt().coerceIn(0, srcWidth - 1)
                val cx = sx shr 1

                val yIdx = (yRowOffset + sx * yPixelStride).coerceIn(0, yLimit - 1)
                val uIdx = (uRowOffset + cx * uPixelStride).coerceIn(0, uLimit - 1)
                val vIdx = (vRowOffset + cx * vPixelStride).coerceIn(0, vLimit - 1)

                val y = (yBuffer.get(yIdx).toInt() and 0xFF) - 16
                val u = (uBuffer.get(uIdx).toInt() and 0xFF) - 128
                val v = (vBuffer.get(vIdx).toInt() and 0xFF) - 128

                val yTerm = 298 * y.coerceAtLeast(0)
                val r = ((yTerm + 409 * v + 128) shr 8).coerceIn(0, 255)
                val g = ((yTerm - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
                val b = ((yTerm + 516 * u + 128) shr 8).coerceIn(0, 255)

                pixels[dstRowOffset + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun applyRotationIfNeeded(bitmap: Bitmap, degrees: Int): Bitmap {
        val normalized = ((degrees % 360) + 360) % 360
        if (normalized == 0) return bitmap
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
        val rotated = runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrNull() ?: return bitmap
        if (rotated !== bitmap) {
            bitmap.recycle()
        }
        return rotated
    }
}
