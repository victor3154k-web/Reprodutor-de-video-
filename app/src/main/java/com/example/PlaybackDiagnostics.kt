package com.example

import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro local e temporário (em memória) para diagnóstico de reprodução.
 * Não armazena caminhos completos, URIs, e-mails, conteúdo do vídeo nem stack traces.
 */
internal object PlaybackDiagnostics {

    private const val MAX_EVENTS = 25

    data class FallbackEvent(
        val timestampMs: Long,
        val fromMode: String,
        val toMode: String,
        val reasonCode: String
    )

    data class ErrorSnapshot(
        val timestampMs: Long,
        val errorCodeName: String,
        val userExplanation: String,
        val mimeType: String?,
        val resolution: String?,
        val decoderMode: String
    )

    private val events = ArrayDeque<FallbackEvent>()
    private var lastError: ErrorSnapshot? = null
    private var activeDecoderMode: String = "AUTO"
    private var currentMimeType: String? = null
    private var currentResolution: String? = null
    private var currentFileNameOnly: String = ""

    @Synchronized
    fun onSessionStarted(fileName: String, mimeType: String?, decoderMode: String) {
        currentFileNameOnly = sanitizeFileName(fileName)
        currentMimeType = mimeType?.takeIf { it.isNotBlank() }
        activeDecoderMode = decoderMode
        currentResolution = null
    }

    @Synchronized
    fun onResolutionChanged(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            currentResolution = "${width}x${height}"
        }
    }

    @Synchronized
    fun recordFallback(fromMode: String, toMode: String, reasonCode: String) {
        activeDecoderMode = toMode
        if (events.size >= MAX_EVENTS) {
            events.removeFirst()
        }
        events.addLast(
            FallbackEvent(
                timestampMs = System.currentTimeMillis(),
                fromMode = fromMode,
                toMode = toMode,
                reasonCode = sanitizeReasonCode(reasonCode)
            )
        )
    }

    @Synchronized
    fun recordError(
        errorCodeName: String,
        userExplanation: String,
        mimeType: String?,
        resolution: String?,
        decoderMode: String
    ) {
        lastError = ErrorSnapshot(
            timestampMs = System.currentTimeMillis(),
            errorCodeName = sanitizeReasonCode(errorCodeName),
            userExplanation = userExplanation.take(240),
            mimeType = mimeType?.takeIf { it.isNotBlank() },
            resolution = resolution?.takeIf { it.isNotBlank() },
            decoderMode = decoderMode
        )
    }

    @Synchronized
    fun clearError() {
        lastError = null
    }

    @Synchronized
    fun getFallbackHistory(): List<FallbackEvent> = events.toList().asReversed()

    @Synchronized
    fun getLastError(): ErrorSnapshot? = lastError

    @Synchronized
    fun getActiveDecoderMode(): String = activeDecoderMode

    @Synchronized
    fun resetForTest() {
        events.clear()
        lastError = null
        activeDecoderMode = "AUTO"
        currentMimeType = null
        currentResolution = null
        currentFileNameOnly = ""
    }

    /**
     * Remove diretórios ou parâmetros de URI caso o nome contenha `/` ou `\`.
     */
    fun sanitizeFileName(rawName: String): String {
        val trimmed = rawName.trim()
        if (trimmed.isBlank()) return "video"
        val afterSlash = trimmed.substringAfterLast('/').substringAfterLast('\\')
        return afterSlash.substringBefore('?').take(120).ifBlank { "video" }
    }

    private fun sanitizeReasonCode(raw: String): String {
        return raw.replace(Regex("[^A-Za-z0-9_\\- ]"), "")
            .trim()
            .take(64)
            .ifBlank { "UNKNOWN" }
    }

    /**
     * Gera um resumo legível e sem dados sensíveis pronto para copiar para a área de transferência.
     */
    @Synchronized
    fun buildShareableReport(
        appVersion: String,
        enginePreferenceLabel: String,
        detectedMime: String?,
        resolution: String?,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): String {
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
        val sb = StringBuilder()
        sb.appendLine("MediaDoc Player $appVersion (SDK $sdkInt)")
        sb.appendLine("Motor selecionado: $enginePreferenceLabel")
        sb.appendLine("Decoder ativo: $activeDecoderMode")
        sb.appendLine("MIME detectado: ${detectedMime?.takeIf { it.isNotBlank() } ?: currentMimeType ?: "N/D"}")
        sb.appendLine("Resolução: ${resolution?.takeIf { it.isNotBlank() } ?: currentResolution ?: "N/D"}")

        if (events.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Trocas de decoder:")
            events.toList().takeLast(8).forEach { ev ->
                val t = timeFmt.format(Date(ev.timestampMs))
                sb.appendLine("- [$t] ${ev.fromMode} -> ${ev.toMode} (${ev.reasonCode})")
            }
        }

        lastError?.let { err ->
            val t = timeFmt.format(Date(err.timestampMs))
            sb.appendLine()
            sb.appendLine("Último erro [$t]: ${err.errorCodeName}")
            sb.appendLine("Resumo: ${err.userExplanation}")
            sb.appendLine("Contexto: decoder=${err.decoderMode}, mime=${err.mimeType ?: "N/D"}, res=${err.resolution ?: "N/D"}")
        }
        return sb.toString().trim()
    }
}
