package com.example

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import java.io.File
import java.util.Locale

/**
 * Helper para legendas externas (.srt, .vtt, .ass/.ssa):
 * - Identifica formatos compatíveis e gera [MediaItem.SubtitleConfiguration] oficiais do Media3
 * - Busca legendas com nome correspondente na mesma pasta (sem recursão e sem bloquear UI)
 * - Respeita URIs com permissão via ContentResolver sem presumir caminho físico
 */
internal object ExternalSubtitleHelper {

    data class SubtitleEntry(
        val uri: Uri,
        val displayName: String,
        val mimeType: String,
        val language: String? = null,
        val isAutoDetected: Boolean = false
    ) {
        val isSsaOrAss: Boolean
            get() = mimeType == MimeTypes.TEXT_SSA
    }

    private val SUPPORTED_EXTENSIONS = mapOf(
        "srt" to MimeTypes.APPLICATION_SUBRIP,
        "vtt" to MimeTypes.TEXT_VTT,
        "ass" to MimeTypes.TEXT_SSA,
        "ssa" to MimeTypes.TEXT_SSA
    )

    fun isSupportedSubtitleName(displayName: String): Boolean {
        return subtitleMimeType(displayName) != null
    }

    fun subtitleMimeType(displayName: String): String? {
        val ext = displayName.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase(Locale.ROOT)
        return SUPPORTED_EXTENSIONS[ext]
    }

    fun baseNameWithoutExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    /**
     * Tenta extrair um código de idioma simples de nomes como `filme.pt-BR.srt` ou `video.en.vtt`.
     */
    fun extractLanguageHint(videoBaseName: String, subtitleName: String): String? {
        val subBase = baseNameWithoutExtension(subtitleName)
        if (!subBase.startsWith(videoBaseName, ignoreCase = true)) return null
        val suffix = subBase.substring(videoBaseName.length).trimStart('.', '-', '_', ' ')
        return suffix.takeIf { it.length in 2..12 && it.matches(Regex("[A-Za-z]{2,3}(-[A-Za-z]{2,4})?")) }
    }

    /**
     * Verifica de forma não-recursiva apenas a mesma pasta do vídeo local por legendas com nome
     * igual ou prefixado pelo nome do vídeo.
     */
    fun findMatchingSubtitleFiles(videoFile: File): List<SubtitleEntry> {
        val parent = videoFile.parentFile ?: return emptyList()
        if (!parent.isDirectory || !parent.canRead()) return emptyList()
        val videoBase = baseNameWithoutExtension(videoFile.name)
        if (videoBase.isBlank()) return emptyList()

        val children = runCatching { parent.listFiles() }.getOrNull() ?: return emptyList()
        return children.mapNotNull { candidate ->
            if (!candidate.isFile || candidate.length() <= 0L) return@mapNotNull null
            val mime = subtitleMimeType(candidate.name) ?: return@mapNotNull null
            val candidateBase = baseNameWithoutExtension(candidate.name)
            val exactMatch = candidateBase.equals(videoBase, ignoreCase = true)
            val prefixedMatch = candidateBase.startsWith("$videoBase.", ignoreCase = true) ||
                candidateBase.startsWith("${videoBase}_", ignoreCase = true) ||
                candidateBase.startsWith("$videoBase-", ignoreCase = true)
            if (!exactMatch && !prefixedMatch) return@mapNotNull null
            SubtitleEntry(
                uri = Uri.fromFile(candidate),
                displayName = candidate.name,
                mimeType = mime,
                language = extractLanguageHint(videoBase, candidate.name),
                isAutoDetected = true
            )
        }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    /**
     * Constrói uma [SubtitleEntry] para uma URI selecionada pelo seletor de documentos do Android.
     * Retorna `null` se a extensão/MIME não for compatível com `.srt`, `.vtt`, `.ass` ou `.ssa`.
     */
    fun buildEntryFromUri(contentResolver: ContentResolver, uri: Uri, videoName: String): SubtitleEntry? {
        val displayName = queryDisplayName(contentResolver, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: return null
        val mimeByExt = subtitleMimeType(displayName)
        val resolvedMime = mimeByExt ?: run {
            val type = runCatching { contentResolver.getType(uri) }.getOrNull()?.lowercase(Locale.ROOT)
            when (type) {
                "application/x-subrip", "text/srt" -> MimeTypes.APPLICATION_SUBRIP
                "text/vtt" -> MimeTypes.TEXT_VTT
                "text/x-ssa", "text/x-ass", "application/x-ass" -> MimeTypes.TEXT_SSA
                else -> null
            }
        } ?: return null

        val lang = extractLanguageHint(baseNameWithoutExtension(videoName), displayName)
        return SubtitleEntry(
            uri = uri,
            displayName = displayName,
            mimeType = resolvedMime,
            language = lang,
            isAutoDetected = false
        )
    }

    enum class SubtitleCompatibility {
        SUPPORTED,
        PARTIAL,
        UNSUPPORTED_ENGINE,
        UNSUPPORTED_FORMAT
    }

    /**
     * Avalia a compatibilidade de um MIME de legenda com o motor selecionado.
     * Mantém o vídeo tocando e orienta o usuário quando houver limitação.
     */
    fun checkEngineCompatibility(
        mimeType: String?,
        engine: PlaybackPrefsStore.EnginePreference
    ): SubtitleCompatibility {
        if (engine == PlaybackPrefsStore.EnginePreference.CHROME) {
            return SubtitleCompatibility.UNSUPPORTED_ENGINE
        }
        return when (mimeType) {
            MimeTypes.APPLICATION_SUBRIP, MimeTypes.TEXT_VTT -> SubtitleCompatibility.SUPPORTED
            MimeTypes.TEXT_SSA -> SubtitleCompatibility.PARTIAL
            else -> SubtitleCompatibility.UNSUPPORTED_FORMAT
        }
    }

    /**
     * Tenta persistir a permissão de leitura da URI (`content://`) quando o provedor suporta.
     * Nunca converte a URI em caminho físico.
     */
    fun tryPersistReadPermission(contentResolver: ContentResolver, uri: Uri): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        return runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        }.getOrDefault(false)
    }

    fun toMedia3Configuration(entry: SubtitleEntry, selectAsDefault: Boolean): MediaItem.SubtitleConfiguration {
        return MediaItem.SubtitleConfiguration.Builder(entry.uri)
            .setMimeType(entry.mimeType)
            .setLabel(entry.displayName)
            .apply {
                if (!entry.language.isNullOrBlank()) setLanguage(entry.language)
                if (selectAsDefault) setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            }
            .build()
    }

    private fun queryDisplayName(contentResolver: ContentResolver, uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) c.getString(idx) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
