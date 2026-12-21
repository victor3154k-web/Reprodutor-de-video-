package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Log
import android.view.Gravity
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
import java.io.File
import java.util.Locale

/**
 * Gerenciador de arquivos embutido com acesso completo a todas as pastas do celular
 * (MANAGE_EXTERNAL_STORAGE no Android 11+ / READ_EXTERNAL_STORAGE no Android 10-).
 *
 * Navega livremente por todo o armazenamento, incluindo pastas ocultas, e identifica
 * vídeos pelos bytes iniciais (magic bytes) sem depender da extensão .mp4 e sem limite de quantidade.
 */
internal class EmbeddedFileManagerController(
    private val context: Context,
    private val rootView: View,
    private val scope: CoroutineScope,
    private val onRequestAllFilesPermission: () -> Unit,
    private val onRequestOpenExternal: () -> Unit,
    private val onOpenVideo: (uri: Uri, detectedMimeType: String?, displayName: String) -> Unit,
    private val onOpenVideoInPip: (uri: Uri, detectedMimeType: String?, displayName: String) -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit,
    private val onOpenFolderQueue: ((items: List<PlaybackQueueManager.QueueItem>, startIndex: Int) -> Unit)? = null
) {
    private val tvTitle: TextView = rootView.findViewById(R.id.tvFmTitle)
    private val tvSubtitle: TextView = rootView.findViewById(R.id.tvFmSubtitle)
    private val btnBack: ImageButton = rootView.findViewById(R.id.btnFmBack)
    private val btnRefresh: ImageButton = rootView.findViewById(R.id.btnFmRefresh)
    private val btnClose: ImageButton = rootView.findViewById(R.id.btnFmClose)
    private val btnFilterBinary: LinearLayout = rootView.findViewById(R.id.btnFmFilterBinary)
    private val ivFilterIcon: ImageView = rootView.findViewById(R.id.ivFmFilterIcon)
    private val tvFilterLabel: TextView = rootView.findViewById(R.id.tvFmFilterLabel)
    private val btnOpenExternal: LinearLayout = rootView.findViewById(R.id.btnFmOpenExternal)
    private val shortcutsContainer: LinearLayout = rootView.findViewById(R.id.fmShortcutsContainer)
    private val progressBar: ProgressBar = rootView.findViewById(R.id.fmProgress)
    private val emptyState: LinearLayout = rootView.findViewById(R.id.fmEmptyState)
    private val tvEmptyTitle: TextView = rootView.findViewById(R.id.tvFmEmptyTitle)
    private val tvEmptyDesc: TextView = rootView.findViewById(R.id.tvFmEmptyDesc)
    private val btnGrantPermission: LinearLayout = rootView.findViewById(R.id.btnFmGrantPermission)
    private val btnEmptyExternal: LinearLayout = rootView.findViewById(R.id.btnFmEmptyExternal)
    private val listView: ListView = rootView.findViewById(R.id.fmListView)

    private val storageRoot: File = Environment.getExternalStorageDirectory()
    private var currentDirectory: File = storageRoot
    private var showVideosOnly: Boolean = true
    private var isTabMode: Boolean = false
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
        btnGrantPermission.setOnClickListener { onRequestAllFilesPermission() }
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

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun setEmbeddedTabMode(enabled: Boolean) {
        isTabMode = enabled
        btnClose.visibility = if (enabled) View.GONE else View.VISIBLE
        updateBackVisibility()
    }

    private fun updateBackVisibility() {
        val atRoot = currentDirectory.absolutePath == storageRoot.absolutePath
        btnBack.visibility = if (isTabMode && atRoot) View.GONE else View.VISIBLE
    }

    /**
     * Abre o gerenciador embutido na raiz do armazenamento (ou recarrega se já estiver em uma pasta).
     */
    fun open() {
        rootView.visibility = View.VISIBLE
        onVisibilityChanged(true)
        updateBackVisibility()
        if (!hasAllFilesAccess()) {
            showPermissionRequiredState()
            return
        }
        rebuildShortcuts()
        reloadCurrentFolder()
    }

    /**
     * Chamado quando o usuário retorna das configurações de permissão de armazenamento.
     */
    fun onPermissionUpdated() {
        if (!isVisible()) return
        if (hasAllFilesAccess()) {
            rebuildShortcuts()
            reloadCurrentFolder()
        } else {
            showPermissionRequiredState()
        }
    }

    fun close() {
        scanJob?.cancel()
        rootView.visibility = View.GONE
        onVisibilityChanged(false)
    }

    /**
     * Sobe um nível de pasta; se estiver na raiz do armazenamento, fecha o gerenciador.
     */
    fun navigateBack(): Boolean {
        if (!isVisible()) return false
        val parent = currentDirectory.parentFile
        if (currentDirectory.absolutePath != storageRoot.absolutePath && parent != null && parent.canRead()) {
            currentDirectory = parent
            reloadCurrentFolder()
            return true
        }
        if (isTabMode) return false
        close()
        return true
    }

    private fun rebuildShortcuts() {
        shortcutsContainer.removeAllViews()
        val candidates = listOf(
            context.getString(R.string.fm_shortcut_root) to storageRoot,
            "Download" to File(storageRoot, "Download"),
            "DCIM" to File(storageRoot, "DCIM"),
            "Movies" to File(storageRoot, "Movies"),
            "Pictures" to File(storageRoot, "Pictures"),
            "Music" to File(storageRoot, "Music"),
            "Documents" to File(storageRoot, "Documents"),
            "Android/media" to File(storageRoot, "Android/media")
        )

        val density = context.resources.displayMetrics.density
        val marginStart = (8 * density).toInt()
        val padH = (14 * density).toInt()

        candidates.forEach { (label, dir) ->
            if (!dir.exists() || !dir.isDirectory) return@forEach
            val chip = TextView(context).apply {
                text = label
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setBackgroundResource(R.drawable.bg_floating_pill)
                gravity = Gravity.CENTER
                minHeight = (48 * density).toInt()
                setPadding(padH, 0, padH, 0)
                isClickable = true
                isFocusable = true
                contentDescription = label
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    this.marginStart = marginStart
                }
                setOnClickListener {
                    currentDirectory = dir
                    reloadCurrentFolder()
                }
            }
            shortcutsContainer.addView(chip)
        }
    }

    private fun reloadCurrentFolder() {
        if (!hasAllFilesAccess()) {
            showPermissionRequiredState()
            return
        }

        val dir = currentDirectory
        scanJob?.cancel()
        updateBackVisibility()
        tvTitle.text = if (dir.absolutePath == storageRoot.absolutePath) {
            context.getString(R.string.fm_title)
        } else {
            dir.name.ifBlank { dir.absolutePath }
        }
        tvSubtitle.text = context.getString(R.string.fm_scanning_binary)
        progressBar.visibility = View.VISIBLE
        emptyState.visibility = View.GONE
        listView.visibility = View.VISIBLE

        scanJob = scope.launch {
            val entries = withContext(Dispatchers.IO) {
                scanDirectory(dir)
            }
            withContext(Dispatchers.Main) {
                allScannedEntries = entries
                progressBar.visibility = View.GONE
                renderFilteredEntries()
            }
        }
    }

    private fun scanDirectory(directory: File): List<FileEntry> {
        val entries = mutableListOf<FileEntry>()
        val parent = directory.parentFile
        if (directory.absolutePath != storageRoot.absolutePath && parent != null && parent.canRead()) {
            entries.add(
                FileEntry(
                    file = parent,
                    uri = Uri.fromFile(parent),
                    name = "..",
                    isDirectory = true,
                    isParentLink = true,
                    sizeBytes = -1L,
                    detectedVideo = null,
                    isDisguisedVideo = false
                )
            )
        }

        val children = runCatching { directory.listFiles() }
            .onFailure { error -> Log.w(TAG, "Erro ao listar ${directory.absolutePath}", error) }
            .getOrNull()
            ?: return entries

        val folders = mutableListOf<FileEntry>()
        val files = mutableListOf<FileEntry>()

        for (child in children) {
            if (child.isDirectory) {
                val quickVideoCount = countVideosQuick(child)
                folders.add(
                    FileEntry(
                        file = child,
                        uri = Uri.fromFile(child),
                        name = child.name,
                        isDirectory = true,
                        isParentLink = false,
                        sizeBytes = -1L,
                        detectedVideo = null,
                        isDisguisedVideo = false,
                        videoCount = quickVideoCount
                    )
                )
            } else if (child.isFile) {
                val size = child.length()
                val detected = if (size == 0L) null else VideoSignatureDetector.detect(child)
                val disguised = detected != null && VideoSignatureDetector.isDisguisedExtension(child.name)
                files.add(
                    FileEntry(
                        file = child,
                        uri = Uri.fromFile(child),
                        name = child.name,
                        isDirectory = false,
                        isParentLink = false,
                        sizeBytes = size,
                        detectedVideo = detected,
                        isDisguisedVideo = disguised
                    )
                )
            }
        }

        val byName = compareBy<FileEntry> { it.name.lowercase(Locale.ROOT) }
        folders.sortWith(byName)
        files.sortWith(compareByDescending<FileEntry> { it.detectedVideo != null }.then(byName))
        entries.addAll(folders)
        entries.addAll(files)
        return entries
    }

    private fun renderFilteredEntries() {
        val visible = if (showVideosOnly) {
            allScannedEntries.filter { it.isDirectory || it.detectedVideo != null }
        } else {
            allScannedEntries
        }

        val folderCount = allScannedEntries.count { it.isDirectory && !it.isParentLink }
        val videoCount = allScannedEntries.count { it.detectedVideo != null }
        tvSubtitle.text = context.getString(
            R.string.fm_summary_format,
            folderCount,
            videoCount
        )

        if (visible.isEmpty()) {
            adapter.submitList(emptyList())
            listView.visibility = View.GONE
            emptyState.visibility = View.VISIBLE
            tvEmptyTitle.setText(R.string.fm_empty_folder_title)
            tvEmptyDesc.setText(
                if (showVideosOnly) R.string.fm_empty_folder_videos_desc
                else R.string.fm_empty_folder_all_desc
            )
            btnGrantPermission.visibility = View.GONE
            btnEmptyExternal.visibility = View.VISIBLE
        } else {
            emptyState.visibility = View.GONE
            listView.visibility = View.VISIBLE
            adapter.submitList(visible)
        }
    }

    private fun showPermissionRequiredState() {
        tvTitle.setText(R.string.fm_title)
        tvSubtitle.setText(R.string.fm_subtitle_default)
        progressBar.visibility = View.GONE
        listView.visibility = View.GONE
        shortcutsContainer.removeAllViews()
        emptyState.visibility = View.VISIBLE
        tvEmptyTitle.setText(R.string.fm_permission_title)
        tvEmptyDesc.setText(R.string.fm_permission_desc)
        btnGrantPermission.visibility = View.VISIBLE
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
            currentDirectory = entry.file
            reloadCurrentFolder()
            return
        }
        val queueCallback = onOpenFolderQueue
        val siblingVideos = allScannedEntries.filter { !it.isDirectory && it.detectedVideo != null }
        if (queueCallback != null && siblingVideos.size > 1 && entry.detectedVideo != null) {
            val startIdx = siblingVideos.indexOfFirst { it.uri == entry.uri }.coerceAtLeast(0)
            val queueItems = siblingVideos.map {
                PlaybackQueueManager.QueueItem(
                    uri = it.uri,
                    displayName = it.name,
                    mimeType = it.detectedVideo?.mimeType,
                    sourceFolder = currentDirectory.name
                )
            }
            PlayerSheetsHelper.showFolderQueuePrompt(
                activity = context,
                folderVideoCount = queueItems.size,
                onOnlyThis = { onOpenVideo(entry.uri, entry.detectedVideo.mimeType, entry.name) },
                onPlayAsQueue = { queueCallback(queueItems, startIdx) }
            )
            return
        }
        onOpenVideo(entry.uri, entry.detectedVideo?.mimeType, entry.name)
    }

    private fun countVideosQuick(dir: File): Int {
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return 0
        var count = 0
        for (item in children) {
            if (!item.isFile || item.length() <= 0L) continue
            val ext = item.extension.lowercase(Locale.ROOT)
            if (ext in KNOWN_VIDEO_EXTENSIONS) {
                count++
            } else if (count < 50 && VideoSignatureDetector.detect(item) != null) {
                count++
            }
        }
        return count
    }

    internal data class FileEntry(
        val file: File,
        val uri: Uri,
        val name: String,
        val isDirectory: Boolean,
        val isParentLink: Boolean,
        val sizeBytes: Long,
        val detectedVideo: VideoSignatureDetector.DetectedVideo?,
        val isDisguisedVideo: Boolean,
        val videoCount: Int = 0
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
                entry.isParentLink -> {
                    holder.icon.setImageResource(R.drawable.ic_back)
                    holder.icon.setColorFilter(ContextCompat.getColor(context, R.color.accent_cyan))
                    holder.badge.visibility = View.GONE
                    holder.meta.text = context.getString(R.string.fm_parent_folder_label)
                    holder.btnPip.visibility = View.GONE
                }
                entry.isDirectory -> {
                    holder.icon.setImageResource(R.drawable.ic_folder)
                    holder.icon.setColorFilter(ContextCompat.getColor(context, R.color.accent_primary))
                    holder.badge.visibility = View.GONE
                    holder.meta.text = if (entry.videoCount == 1) {
                        context.getString(R.string.folder_video_count_format, 1)
                    } else if (entry.videoCount > 1) {
                        context.getString(R.string.folder_video_count_plural, entry.videoCount)
                    } else {
                        context.getString(R.string.fm_folder_label)
                    }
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
        private val KNOWN_VIDEO_EXTENSIONS = setOf(
            "mp4", "m4v", "mkv", "webm", "mov", "3gp", "avi", "flv", "wmv", "ts", "m2ts", "ogv", "mpg", "mpeg"
        )
    }
}
