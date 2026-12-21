package com.example

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

/**
 * Gerenciador de fila de reprodução sequencial do player principal.
 * Mantém a lista de vídeos, o índice atual, suporta reordenação/remoção preservando
 * o item em reprodução e converte itens em [MediaItem] compatíveis com Media3.
 */
internal class PlaybackQueueManager {

    data class QueueItem(
        val uri: Uri,
        val displayName: String,
        val mimeType: String?,
        val sourceFolder: String? = null
    )

    private val items: MutableList<QueueItem> = mutableListOf()

    var currentIndex: Int = -1
        private set

    fun snapshot(): List<QueueItem> = items.toList()

    fun size(): Int = items.size

    fun hasQueue(): Boolean = items.size > 1

    fun currentItem(): QueueItem? = items.getOrNull(currentIndex)

    fun hasPrevious(): Boolean = items.size > 1 && currentIndex > 0

    fun hasNext(): Boolean = items.size > 1 && currentIndex in 0 until items.lastIndex

    fun replace(newItems: List<QueueItem>, startIndex: Int = 0): QueueItem? {
        items.clear()
        items.addAll(newItems.filter { it.uri.toString().isNotBlank() })
        currentIndex = if (items.isEmpty()) -1 else startIndex.coerceIn(0, items.lastIndex)
        return currentItem()
    }

    fun setSingle(item: QueueItem): QueueItem {
        items.clear()
        items.add(item)
        currentIndex = 0
        return item
    }

    fun selectIndex(index: Int): QueueItem? {
        if (index !in items.indices) return null
        currentIndex = index
        return items[index]
    }

    fun indexOfUri(uri: Uri): Int = items.indexOfFirst { it.uri == uri }

    /**
     * Remove um item da fila e ajusta [currentIndex] para preservar o vídeo ativo quando possível.
     */
    fun removeAt(index: Int): QueueItem? {
        if (index !in items.indices) return null
        val removed = items.removeAt(index)
        currentIndex = when {
            items.isEmpty() -> -1
            index < currentIndex -> currentIndex - 1
            index == currentIndex -> currentIndex.coerceIn(0, items.lastIndex)
            else -> currentIndex
        }
        return removed
    }

    /**
     * Move um item de [fromIndex] para [toIndex], mantendo o vídeo atual e o índice corretos.
     */
    fun moveItem(fromIndex: Int, toIndex: Int): Boolean {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) {
            return false
        }
        val moved = items.removeAt(fromIndex)
        items.add(toIndex, moved)
        currentIndex = when {
            currentIndex == fromIndex -> toIndex
            fromIndex < currentIndex && toIndex >= currentIndex -> currentIndex - 1
            fromIndex > currentIndex && toIndex <= currentIndex -> currentIndex + 1
            else -> currentIndex
        }
        return true
    }

    /**
     * Remove itens inacessíveis preservando o restante da fila e mantendo o item atual alinhado.
     * Retorna um par `(itensAcessiveis, itensIgnorados)`.
     */
    fun filterAccessible(predicate: (QueueItem) -> Boolean): Pair<List<QueueItem>, List<QueueItem>> {
        val currentUri = currentItem()?.uri
        val accessible = mutableListOf<QueueItem>()
        val skipped = mutableListOf<QueueItem>()
        items.forEach { item ->
            val ok = runCatching { predicate(item) }.getOrDefault(false)
            if (ok) accessible.add(item) else skipped.add(item)
        }
        if (skipped.isNotEmpty()) {
            items.clear()
            items.addAll(accessible)
            currentIndex = when {
                items.isEmpty() -> -1
                currentUri != null -> items.indexOfFirst { it.uri == currentUri }.let { if (it >= 0) it else 0 }
                else -> 0
            }
        }
        return accessible.toList() to skipped.toList()
    }

    fun moveRelative(delta: Int, wrapAround: Boolean = false): QueueItem? {
        if (items.isEmpty()) return null
        val base = if (currentIndex < 0) 0 else currentIndex
        val next = if (wrapAround) {
            ((base + delta) % items.size + items.size) % items.size
        } else {
            val candidate = base + delta
            if (candidate !in items.indices) return null
            candidate
        }
        currentIndex = next
        return items[next]
    }

    fun syncCurrentIndex(index: Int) {
        if (index in items.indices) {
            currentIndex = index
        }
    }

    fun clear() {
        items.clear()
        currentIndex = -1
    }

    fun toMediaItems(
        subtitleConfigsByUri: Map<String, List<MediaItem.SubtitleConfiguration>> = emptyMap()
    ): List<MediaItem> {
        return items.map { item ->
            val safeTitle = PlaybackDiagnostics.sanitizeFileName(item.displayName)
            MediaItem.Builder()
                .setMediaId(item.uri.toString())
                .setUri(item.uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(safeTitle)
                        .build()
                )
                .apply {
                    if (!item.mimeType.isNullOrBlank()) setMimeType(item.mimeType)
                    val subs = subtitleConfigsByUri[item.uri.toString()]
                    if (!subs.isNullOrEmpty()) setSubtitleConfigurations(subs)
                }
                .build()
        }
    }
}
