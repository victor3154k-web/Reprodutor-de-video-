package com.example

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

/**
 * Utilitário dedicado à abertura externa de vídeo no Chrome via `Content / IntentDispatcher`.
 * - Mantém URIs `content://` intactas.
 * - Converte URIs `file://` locais em `content://` via [FileProvider] para garantir uso prioritário
 *   de `Content / IntentDispatcher` mesmo para arquivos da biblioteca interna ou renomeados.
 * - Normaliza MIME types genéricos (application/octet-stream ou wildcard) para `video/mp4` / `video/`.
 */
internal object ChromeIntentHelper {

    const val CHROME_PACKAGE = "com.android.chrome"
    const val CHROME_INTENT_DISPATCHER = "com.google.android.apps.chrome.IntentDispatcher"

    fun fileProviderAuthority(context: Context): String = "${context.packageName}.fileprovider"

    /**
     * Garante uma URI `content://` sempre que possível, preservando URIs `content://` existentes
     * e convertendo URIs `file://` locais via [FileProvider].
     */
    fun ensureContentUri(context: Context, uri: Uri): Uri? {
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "content" -> uri
            "file" -> {
                val path = uri.path ?: return null
                val file = File(path)
                if (!file.exists() || !file.isFile || !file.canRead()) return null
                runCatching {
                    FileProvider.getUriForFile(context, fileProviderAuthority(context), file)
                }.getOrNull()
            }
            else -> null
        }
    }

    /**
     * Escolhe o melhor MIME `video/` válido, ignorando dicas genéricas como
     * `application/octet-stream` ou wildcard (comum em arquivos renomeados/sem extensão).
     */
    fun normalizeVideoMimeType(
        hintMimeType: String?,
        detectedMimeType: String?,
        resolverMimeType: String?,
        extensionMimeType: String?
    ): String {
        val candidates = listOf(hintMimeType, detectedMimeType, resolverMimeType, extensionMimeType)
        for (raw in candidates) {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (cleaned.startsWith("video/") && cleaned != "video/*") {
                return cleaned
            }
        }
        return "video/mp4"
    }

    /**
     * Constrói o Intent explícito para `com.google.android.apps.chrome.IntentDispatcher`
     * usando URI `content://` e concessão temporária de leitura.
     */
    fun buildDispatcherIntent(contentUri: Uri, mimeType: String): Intent {
        return buildBaseContentIntent(contentUri, mimeType).apply {
            component = ComponentName(CHROME_PACKAGE, CHROME_INTENT_DISPATCHER)
        }
    }

    /**
     * Alternativa com escopo de pacote (`com.android.chrome`) caso o componente explícito
     * varie em alguma versão/build do Chrome.
     */
    fun buildPackageIntent(contentUri: Uri, mimeType: String): Intent {
        return buildBaseContentIntent(contentUri, mimeType).apply {
            setPackage(CHROME_PACKAGE)
        }
    }

    private fun buildBaseContentIntent(contentUri: Uri, mimeType: String): Intent {
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, mimeType)
            clipData = ClipData.newRawUri("", contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
    }
}
