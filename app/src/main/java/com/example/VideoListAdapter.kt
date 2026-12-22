package com.example

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Adapter reutilizável para exibir a biblioteca de vídeos em lista ou grade (2 colunas),
 * com miniaturas 16:9 arredondadas carregadas em cache, badge de duração, favorito,
 * chip de "Continuar de..." e seleção múltipla.
 */
internal class VideoListAdapter(
    private val context: Context,
    private val repository: VideoLibraryRepository,
    private val prefs: PlaybackPrefsStore,
    private val scope: CoroutineScope,
    private val onClick: (VideoLibraryRepository.VideoItem) -> Unit,
    private val onLongClick: (VideoLibraryRepository.VideoItem) -> Unit,
    private val onToggleFavorite: (VideoLibraryRepository.VideoItem) -> Unit,
    private val onMoreClick: (VideoLibraryRepository.VideoItem) -> Unit
) : BaseAdapter() {

    private var items: List<VideoLibraryRepository.VideoItem> = emptyList()
    private var isGrid: Boolean = false
    private var selectedUris: Set<String> = emptySet()
    private val inflater = LayoutInflater.from(context)

    fun submit(
        newItems: List<VideoLibraryRepository.VideoItem>,
        gridMode: Boolean,
        selected: Set<String>
    ) {
        items = newItems
        isGrid = gridMode
        selectedUris = selected
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = if (isGrid) 1 else 0
    override fun getViewTypeCount(): Int = 2
    override fun getCount(): Int = items.size
    override fun getItem(position: Int): VideoLibraryRepository.VideoItem = items[position]
    override fun getItemId(position: Int): Long = items[position].uri.toString().hashCode().toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val layoutRes = if (isGrid) R.layout.item_video_grid else R.layout.item_video_list
        val view: View
        val holder: ViewHolder
        if (convertView == null || convertView.getTag(R.id.tvVideoTitle) != isGrid) {
            view = inflater.inflate(layoutRes, parent, false)
            holder = ViewHolder(
                root = view.findViewById(R.id.videoItemRoot),
                thumbContainer = view.findViewById(R.id.thumbContainer),
                ivThumb = view.findViewById(R.id.ivVideoThumb),
                ivPlaceholder = view.findViewById(R.id.ivVideoThumbPlaceholder),
                selectedScrim = view.findViewById(R.id.viewSelectedScrim),
                ivSelectCheck = view.findViewById(R.id.ivSelectCheck),
                tvDuration = view.findViewById(R.id.tvVideoDuration),
                tvTitle = view.findViewById(R.id.tvVideoTitle),
                tvMeta = view.findViewById(R.id.tvVideoMeta),
                tvResume = view.findViewById(R.id.tvVideoResume),
                btnFavorite = view.findViewById(R.id.btnVideoFavorite),
                btnMore = view.findViewById(R.id.btnVideoMore)
            )
            view.tag = holder
            view.setTag(R.id.tvVideoTitle, isGrid)
        } else {
            view = convertView
            holder = view.tag as ViewHolder
        }

        val item = items[position]
        val uriKey = item.uri.toString()
        val isSelected = selectedUris.contains(uriKey)
        val isFav = prefs.isFavorite(uriKey)
        val savedPos = prefs.getSavedPosition(uriKey)

        // Mantém proporção 16:9 exata no modo grade
        if (isGrid && parent != null && parent.width > 0) {
            val density = context.resources.displayMetrics.density
            val colWidth = ((parent.width - (42 * density)) / 2f).toInt().coerceAtLeast(100)
            val targetHeight = (colWidth * 9f / 16f).toInt()
            if (holder.thumbContainer.layoutParams.height != targetHeight) {
                holder.thumbContainer.layoutParams.height = targetHeight
                holder.thumbContainer.requestLayout()
            }
        }

        holder.tvTitle.text = item.displayName
        val sizeText = VideoLibraryRepository.formatBytes(item.sizeBytes)
        holder.tvMeta.text = if (item.isDisguisedBinary) {
            val fmt = item.detectedFormatLabel?.takeIf { it.isNotBlank() } ?: "BIN"
            val badge = if (fmt == "BIN") "BIN" else context.getString(R.string.video_format_bin_badge, fmt)
            "$sizeText · $badge · ${item.folderName}"
        } else {
            "$sizeText · ${item.folderName}"
        }
        holder.tvDuration.text = VideoLibraryRepository.formatDuration(item.durationMs)

        if (savedPos > 0L) {
            holder.tvResume.text = context.getString(
                R.string.resume_badge_format,
                VideoLibraryRepository.formatDuration(savedPos)
            )
            holder.tvResume.visibility = View.VISIBLE
        } else {
            holder.tvResume.visibility = View.GONE
        }

        // Seleção múltipla sutil
        holder.root.setBackgroundResource(
            if (isSelected) R.drawable.bg_selected_card else R.drawable.bg_list_item
        )
        holder.selectedScrim.visibility = if (isSelected) View.VISIBLE else View.GONE
        holder.ivSelectCheck.visibility = if (isSelected) View.VISIBLE else View.GONE

        // Favorito
        holder.btnFavorite.setImageResource(
            if (isFav) R.drawable.ic_star_filled else R.drawable.ic_star_outline
        )
        holder.btnFavorite.setColorFilter(
            ContextCompat.getColor(
                context,
                if (isFav) R.color.accent_primary else R.color.text_secondary
            )
        )
        holder.btnFavorite.setOnClickListener { onToggleFavorite(item) }
        holder.btnMore.setOnClickListener { onMoreClick(item) }

        // Miniatura assíncrona com cancelamento em reciclagem para evitar disputa de decoders
        holder.thumbJob?.cancel()
        holder.ivThumb.tag = uriKey
        holder.ivThumb.setImageDrawable(null)
        holder.ivPlaceholder.visibility = View.VISIBLE
        holder.thumbJob = scope.launch {
            val bitmap = repository.loadThumbnail(item.uri, hintDurationMs = item.durationMs)
            if (isActive && bitmap != null && holder.ivThumb.tag == uriKey) {
                withContext(Dispatchers.Main) {
                    if (holder.ivThumb.tag == uriKey) {
                        holder.ivThumb.setImageBitmap(bitmap)
                        holder.ivPlaceholder.visibility = View.GONE
                    }
                }
            }
        }

        view.setOnClickListener { onClick(item) }
        view.setOnLongClickListener {
            onLongClick(item)
            true
        }
        return view
    }

    private class ViewHolder(
        val root: View,
        val thumbContainer: FrameLayout,
        val ivThumb: ImageView,
        val ivPlaceholder: ImageView,
        val selectedScrim: View,
        val ivSelectCheck: ImageView,
        val tvDuration: TextView,
        val tvTitle: TextView,
        val tvMeta: TextView,
        val tvResume: TextView,
        val btnFavorite: ImageButton,
        val btnMore: ImageButton,
        var thumbJob: Job? = null
    )
}
