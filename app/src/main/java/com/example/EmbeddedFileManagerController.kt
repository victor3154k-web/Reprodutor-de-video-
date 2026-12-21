package com.example

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Gerenciador de arquivos embutido baseado em Storage Access Framework (SAF),
 * zero permissões amplas de armazenamento.
 *
 * Navega por pastas e identifica vídeos lendo os bytes iniciais (assinaturas binárias)
 * de cada arquivo, encontrando vídeos mesmo renomeados (.bin, .dat, sem extensão).
 */
internal class EmbeddedFileManagerController(
    private val context: Context,
    private val rootView: View,
    private val scope: CoroutineScope,
    private val onRequestPickFolder: () -> Unit,
    private val onRequestOpenExternal: () -> Unit,
    private val onOpenVideo: (uri: Uri, detectedMimeType: String?, displayName: String) -> Unit,
    private val onOpenVideoInPip: (uri: Uri, detectedMimeType: String?, displayName: String) -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val contentResolver = context.contentResolver

    private val tvTitle: TextView = rootView.findViewById(R.id.tvFmTitle)
    private val tvSubtitle: TextView = rootView.findViewById(R.id.tvFmSubtitle)
    private val btnBack: ImageButton = rootView.findViewById(R.id.btnFmBack)
    private val btnRefresh: ImageButton = rootView.findViewById(R.id.btnFmRefresh)
    private val btnClose: ImageButton = rootView.findViewById(R.id.btnFmClose)
    private val btnPickFolder: LinearLayout = rootView.findViewById(R.id.btnFmPickFolder)
    private val btnFilterBinary: LinearLayout = rootView.findViewById(R.id.btnFmFilterBinary)
    private val ivFilterIcon: ImageView = rootView.findViewById(R.id.ivFmFilterIcon)
    private val tvFilterLabel: TextView = rootView.findViewById(R.id.tvFmFilterLabel)
    private val btnOpenExternal: LinearLayout = rootView.findViewById(R.id.btnFmOpenExternal)
    private val progressBar: ProgressBar = rootView.findViewById(R.id.fmProgress)
    private val emptyState: LinearLayout = rootView.findViewById(R.id.fmEmptyState)
    private val tvEmptyTitle: TextView = rootView.findViewById(R.id.tvFmEmptyTitle)
    private val tvEmptyDesc: TextView = rootView.findViewById(R.id.tvFmEmptyDesc)
    private val btnEmptyPickFolder: LinearLayout = rootView.findViewById(R.id.btnFmEmptyPickFolder)
    private val btnEmptyExternal: LinearLayout = rootView.findViewById(R.id.btnFmEmptyExternal)
    private val listView: ListView = rootView.findViewById(R.id.fmListView)

    private val folderStack = ArrayDeque<FolderNode>()
    private var currentTreeUri: Uri? = null
    private var showVideosOnly: Boolean = true
    private var allScannedEntries: List<FileEntry> = emptyList()
    private var scanJob: Job? = null

    private val adapter = FileEntryAdapter(
        context = context,
        onItemClick = { entry -> handleEntryClick(entry) },
        onPipClick = { entry ->
            if (entry.detectedVideo != null) {
                onOpenVideoInPip(entry.uri, entry.detectedVideo.mimeType, entry.name)
            }
        }
    )

    init {
        listView.adapter = adapter
        btnBack.setOnClickListener { navigateBack() }
        btnClose.setOnClickListener { close() }
        btnRefresh.setOnClickListener { reloadCurrentFolder() }
        btnPickFolder.setOnClickListener { onRequestPickFolder() }
        btnEmptyPickFolder.setOnClickListener { onRequestPickFolder() }
        btnOpenExternal.setOnClickListener { onRequestOpenExternal() }
        btnEmptyExternal.setOnClickListener { onRequestOpenExternal() }
        btnFilterBinary.setOnClickListener {
            showVideosOnly = !showVideosOnly
            updateFilterUi()
            renderFilteredEntries()
        }
        updateFilterUi()
    }

    fun isVisible(): Boolean = rootView.visibility == View.VISIBLE

    /**
     * Abre o gerenciador embutido, restaurando automaticamente a última pasta permitida se existir.
     */
    fun open() {
        rootView.visibility = View.VISIBLE
        onVisibilityChanged(true)

        if (currentTreeUri == null) {
            restoreLastFolderIfValid()
        }

        if (currentTreeUri == null) {
            showNoFolderState()
        } else if (allScannedEntries.isEmpty() && scanJob?.isActive != true) {
            reloadCurrentFolder()
        }
    }

    fun close() {
        scanJob?.cancel()
        rootView.visibility = View.GONE
        onVisibilityChanged(false)
    }

    /**
     * Volta um nível de pasta; se estiver na raiz, fecha o gerenciador.
     */
    fun navigateBack(): Boolean {
        if (!isVisible()) return false
        if (folderStack.size > 1) {
            folderStack.removeLast()
            reloadCurrentFolder()
            return true
        }
        close()
        return true
    }

    /**
     * Define a pasta selecionada via ActivityResultContracts.OpenDocumentTree().
     */
    fun setRootFolder(treeUri: Uri) {
        prefs.edit().putString(KEY_LAST_TREE_URI, treeUri.toString()).apply()
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootName = resolveFolderDisplayName(treeUri, rootDocId)
        currentTreeUri = treeUri
        folderStack.clear()
        folderStack.addLast(FolderNode(documentId = rootDocId, name = rootName))
        if (!isVisible()) {
            rootView.visibility = View.VISIBLE
            onVisibilityChanged(true)
        }
        reloadCurrentFolder()
    }

    private fun restoreLastFolderIfValid() {
        val saved = prefs.getString(KEY_LAST_TREE_URI, null) ?: return
        val uri = runCatching { Uri.parse(saved) }.getOrNull() ?: return
        val hasPermission = contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == uri && perm.isReadPermission
        }
        if (!hasPermission) {
            prefs.edit().remove(KEY_LAST_TREE_URI).apply()
            return
        }
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return
        currentTreeUri = uri
        folderStack.clear()
        folderStack.addLast(FolderNode(documentId = rootDocId, name = resolveFolderDisplayName(uri, rootDocId)))
    }

    private fun reloadCurrentFolder() {
        val treeUri = currentTreeUri ?: run {
            showNoFolderState()
            return
        }
        val currentNode = folderStack.lastOrNull() ?: return

        scanJob?.cancel()
        tvTitle.text = currentNode.name
        tvSubtitle.text = context.getString(R.string.fm_scanning_binary)
        progressBar.visibility = View.VISIBLE
        emptyState.visibility = View.GONE
        listView.visibility = View.VISIBLE

        scanJob = scope.launch {
            val entries = withContext(Dispatchers.IO) {
                scanDirectory(treeUri, currentNode.documentId)
            }
            withContext(Dispatchers.Main) {
                allScannedEntries = entries
                progressBar.visibility = View.GONE
                renderFilteredEntries()
            }
        }
    }

    private fun scanDirectory(treeUri: Uri, parentDocId: String): List<FileEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )

        val folders = mutableListOf<FileEntry>()
        val files = mutableListOf<FileEntry>()

        runCatching {
            contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                    val displayName = (if (nameIdx >= 0) cursor.getString(nameIdx) else null)
                        ?.takeIf { it.isNotBlank() } ?: docId
                    val docMime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    val sizeBytes = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else -1L
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

                    if (docMime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        folders.add(
                            FileEntry(
                                documentId = docId,
                                uri = docUri,
                                name = displayName,
                                isDirectory = true,
                                sizeBytes = -1L,
                                detectedVideo = null,
                                isDisguisedVideo = false
                            )
                        )
                    } else {
                        // Ignora arquivos obviamente vazios
                        val detected = if (sizeBytes == 0L) {
                            null
                        } else {
                            VideoSignatureDetector.detect(contentResolver, docUri)
                        }
                        val disguised = detected != null && VideoSignatureDetector.isDisguisedExtension(displayName)
                        files.add(
                            FileEntry(
                                documentId = docId,
                                uri = docUri,
                                name = displayName,
                                isDirectory = false,
                                sizeBytes = sizeBytes,
                                detectedVideo = detected,
                                isDisguisedVideo = disguised
                            )
                        )
                    }
                }
            }
        }.onFailure { error ->
            Log.w(TAG, "Erro ao listar pasta SAF: $parentDocId", error)
        }

        val comparator = compareBy<FileEntry> { it.name.lowercase(Locale.ROOT) }
        folders.sortWith(comparator)
        files.sortWith(compareByDescending<FileEntry> { it.detectedVideo != null }.then(comparator))
        return folders + files
    }

    private fun renderFilteredEntries() {
        val visible = if (showVideosOnly) {
            allScannedEntries.filter { it.isDirectory || it.detectedVideo != null }
        } else {
            allScannedEntries
        }

        val folderCount = allScannedEntries.count { it.isDirectory }
        val videoCount = allScannedEntries.count { it.detectedVideo != null }
        val pathSummary = folderStack.joinToString(" / ") { it.name }
        tvSubtitle.text = context.getString(R.string.fm_summary_format, folderCount, videoCount, pathSummary)

        if (visible.isEmpty()) {
            adapter.submitList(emptyList())
            listView.visibility = View.GONE
            emptyState.visibility = View.VISIBLE
            tvEmptyTitle.setText(R.string.fm_empty_folder_title)
            tvEmptyDesc.setText(
                if (showVideosOnly) R.string.fm_empty_folder_videos_desc
                else R.string.fm_empty_folder_all_desc
            )
            btnEmptyPickFolder.visibility = View.VISIBLE
            btnEmptyExternal.visibility = View.VISIBLE
        } else {
            emptyState.visibility = View.GONE
            listView.visibility = View.VISIBLE
            adapter.submitList(visible)
        }
    }

    private fun showNoFolderState() {
        tvTitle.setText(R.string.fm_title)
        tvSubtitle.setText(R.string.fm_subtitle_default)
        progressBar.visibility = View.GONE
        listView.visibility = View.GONE
        emptyState.visibility = View.VISIBLE
        tvEmptyTitle.setText(R.string.fm_empty_no_folder_title)
        tvEmptyDesc.setText(R.string.fm_empty_no_folder_desc)
        btnEmptyPickFolder.visibility = View.VISIBLE
        btnEmptyExternal.visibility = View.VISIBLE
    }

    private fun updateFilterUi() {
        val color = ContextCompat.getColor(
            context,
            if (showVideosOnly) R.color.accent_cyan else R.color.text_primary
        )
        btnFilterBinary.setBackgroundResource(
            if (showVideosOnly) R.drawable.bg_control_pill_active else R.drawable.bg_floating_pill
        )
        ivFilterIcon.setColorFilter(color)
        tvFilterLabel.setTextColor(color)
        tvFilterLabel.setText(
            if (showVideosOnly) R.string.fm_filter_videos_only else R.string.fm_filter_all_files
        )
    }

    private fun handleEntryClick(entry: FileEntry) {
        if (entry.isDirectory) {
            folderStack.addLast(FolderNode(documentId = entry.documentId, name = entry.name))
            reloadCurrentFolder()
            return
        }
        val detectedMime = entry.detectedVideo?.mimeType
        onOpenVideo(entry.uri, detectedMime, entry.name)
    }

    private fun resolveFolderDisplayName(treeUri: Uri, rootDocId: String): String {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val queried = runCatching {
            contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        val fallback = rootDocId.substringAfterLast(':', rootDocId).substringAfterLast('/')
        return fallback.ifBlank { context.getString(R.string.fm_title) }
    }

    private data class FolderNode(val documentId: String, val name: String)

    internal data class FileEntry(
        val documentId: String,
        val uri: Uri,
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val detectedVideo: VideoSignatureDetector.DetectedVideo?,
        val isDisguisedVideo: Boolean
    )

    private class FileEntryAdapter(
        private val context: Context,
        private val onItemClick: (FileEntry) -> Unit,
        private val onPipClick: (FileEntry) -> Unit
    ) : BaseAdapter() {

        private var items: List<FileEntry> = emptyList()
        private val inflater = LayoutInflater.from(context)

        fun submitList(newItems: List<FileEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): FileEntry = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val holder: ViewHolder
            val view: View
            if (convertView == null) {
                view = inflater.inflate(R.layout.item_file_entry, parent, false)
                holder = ViewHolder(
                    icon = view.findViewById(R.id.ivEntryIcon),
                    name = view.findViewById(R.id.tvEntryName),
                    badge = view.findViewById(R.id.tvEntryBadge),
                    meta = view.findViewById(R.id.tvEntryMeta),
                    btnPip = view.findViewById(R.id.btnEntryPip)
                )
                view.tag = holder
            } else {
                view = convertView
                holder = view.tag as ViewHolder
            }

            val entry = items[position]
            holder.name.text = entry.name

            when {
                entry.isDirectory -> {
                    holder.icon.setImageResource(R.drawable.ic_folder)
                    holder.icon.setColorFilter(ContextCompat.getColor(context, R.color.accent_cyan))
                    holder.badge.visibility = View.GONE
                    holder.meta.text = context.getString(R.string.fm_folder_label)
                    holder.btnPip.visibility = View.GONE
                }
                entry.detectedVideo != null -> {
                    val video = entry.detectedVideo
                    holder.icon.setImageResource(R.drawable.ic_play_film)
                    holder.icon.clearColorFilter()
                    holder.badge.visibility = View.VISIBLE
                    holder.badge.text = if (entry.isDisguisedVideo) {
                        context.getString(R.string.fm_badge_binary_disguised, video.formatLabel)
                    } else {
                        video.formatLabel
                    }
                    val sizeText = formatBytes(entry.sizeBytes)
                    holder.meta.text = if (sizeText != null) {
                        "$sizeText · ${video.signatureDetail}"
                    } else {
                        video.signatureDetail
                    }
                    holder.btnPip.visibility = View.VISIBLE
                    holder.btnPip.setOnClickListener { onPipClick(entry) }
                }
                else -> {
                    holder.icon.setImageResource(R.drawable.ic_file_generic)
                    holder.icon.setColorFilter(ContextCompat.getColor(context, R.color.text_secondary))
                    holder.badge.visibility = View.GONE
                    holder.meta.text = formatBytes(entry.sizeBytes) ?: context.getString(R.string.fm_unknown_file)
                    holder.btnPip.visibility = View.GONE
                }
            }

            view.setOnClickListener { onItemClick(entry) }
            return view
        }

        private class ViewHolder(
            val icon: ImageView,
            val name: TextView,
            val badge: TextView,
            val meta: TextView,
            val btnPip: ImageButton
        )

        private fun formatBytes(bytes: Long): String? {
            if (bytes < 0L) return null
            return when {
                bytes >= 1_073_741_824L -> String.format(Locale.ROOT, "%.2f GB", bytes / 1_073_741_824.0)
                bytes >= 1_048_576L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
                bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
                else -> "$bytes B"
            }
        }
    }

    companion object {
        private const val TAG = "EmbeddedFileManager"
        private const val PREFS_NAME = "mediadoc_file_manager"
        private const val KEY_LAST_TREE_URI = "last_tree_uri"
    }
}
