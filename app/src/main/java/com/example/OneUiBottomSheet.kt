package com.example

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Painel inferior estilo Samsung One UI 6/7 construído nativamente em Views/XML:
 * - Cantos superiores arredondados (28dp)
 * - Arrastar para baixo para dispensar
 * - Suporte a tema claro/escuro e modo escuro dedicado do player
 * - Itens grandes (>= 56dp) fáceis de tocar
 */
internal class OneUiBottomSheet(
    private val context: Context,
    title: CharSequence,
    subtitle: CharSequence? = null,
    private val darkSurface: Boolean = false
) {
    private val dialog: Dialog = Dialog(context, R.style.Theme_OneUiBottomSheet)
    private val inflater: LayoutInflater = LayoutInflater.from(context)
    private val rootView: View = inflater.inflate(R.layout.layout_bottom_sheet, null)
    private val container: LinearLayout = rootView.findViewById(R.id.sheetContainer)
    private val contentLayout: LinearLayout = rootView.findViewById(R.id.sheetContent)
    private val scrollView: ScrollView = rootView.findViewById(R.id.sheetScroll)
    private val tvTitle: TextView = rootView.findViewById(R.id.tvSheetTitle)
    private val tvSubtitle: TextView = rootView.findViewById(R.id.tvSheetSubtitle)
    private val btnClose: ImageButton = rootView.findViewById(R.id.btnSheetClose)
    private val backdrop: View = rootView.findViewById(R.id.sheetBackdrop)

    private val density = context.resources.displayMetrics.density
    private var dismissOnOptionClick = true

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(rootView)

        tvTitle.text = title
        if (!subtitle.isNullOrBlank()) {
            tvSubtitle.text = subtitle
            tvSubtitle.visibility = View.VISIBLE
        }

        if (darkSurface) {
            container.setBackgroundResource(R.drawable.bg_bottom_sheet_dark)
            tvTitle.setTextColor(ContextCompat.getColor(context, R.color.player_text_primary))
            tvSubtitle.setTextColor(ContextCompat.getColor(context, R.color.player_text_secondary))
            btnClose.setColorFilter(ContextCompat.getColor(context, R.color.player_text_secondary))
            rootView.findViewById<View>(R.id.sheetHandle).setBackgroundColor(Color.parseColor("#66FFFFFF"))
        }

        btnClose.setOnClickListener { dismiss() }
        backdrop.setOnClickListener { dismiss() }

        // Respeita barra de navegação por gestos
        val baseBottom = container.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            container.updatePadding(bottom = baseBottom + navBars.bottom)
            insets
        }

        // Limita altura máxima a 72% da tela para manter contexto visual
        val maxHeight = (context.resources.displayMetrics.heightPixels * 0.72f).toInt()
        scrollView.viewTreeObserver.addOnGlobalLayoutListener {
            if (scrollView.height > maxHeight) {
                val lp = scrollView.layoutParams
                lp.height = maxHeight
                scrollView.layoutParams = lp
            }
        }

        attachSwipeToDismiss()

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    fun addSectionHeader(text: CharSequence): OneUiBottomSheet {
        val header = TextView(context).apply {
            this.text = text
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (darkSurface) R.color.player_text_secondary else R.color.text_secondary
                )
            )
            setPadding((8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt(), (6 * density).toInt())
        }
        contentLayout.addView(header)
        return this
    }

    fun addOption(
        title: CharSequence,
        subtitle: CharSequence? = null,
        iconRes: Int? = null,
        selected: Boolean = false,
        valueText: CharSequence? = null,
        keepOpen: Boolean = false,
        onClick: () -> Unit
    ): OneUiBottomSheet {
        val row = inflater.inflate(R.layout.item_sheet_option, contentLayout, false)
        val ivIcon = row.findViewById<ImageView>(R.id.ivOptionIcon)
        val tvTitle = row.findViewById<TextView>(R.id.tvOptionTitle)
        val tvSubtitle = row.findViewById<TextView>(R.id.tvOptionSubtitle)
        val tvValue = row.findViewById<TextView>(R.id.tvOptionValue)
        val ivCheck = row.findViewById<ImageView>(R.id.ivOptionCheck)

        tvTitle.text = title
        if (!subtitle.isNullOrBlank()) {
            tvSubtitle.text = subtitle
            tvSubtitle.visibility = View.VISIBLE
        }
        if (!valueText.isNullOrBlank()) {
            tvValue.text = valueText
            tvValue.visibility = View.VISIBLE
        }

        val accent = ContextCompat.getColor(context, R.color.accent_primary)
        val primaryText = ContextCompat.getColor(
            context,
            if (darkSurface) R.color.player_text_primary else R.color.text_primary
        )
        val secondaryText = ContextCompat.getColor(
            context,
            if (darkSurface) R.color.player_text_secondary else R.color.text_secondary
        )

        row.setBackgroundResource(
            when {
                darkSurface && selected -> R.drawable.bg_player_pill_active
                darkSurface -> R.drawable.bg_player_pill
                selected -> R.drawable.bg_selected_card
                else -> R.drawable.bg_list_item
            }
        )

        tvTitle.setTextColor(if (selected) accent else primaryText)
        tvSubtitle.setTextColor(secondaryText)

        if (iconRes != null) {
            ivIcon.setImageResource(iconRes)
            ivIcon.setColorFilter(if (selected) accent else primaryText)
            ivIcon.visibility = View.VISIBLE
        }

        if (selected) {
            ivCheck.setColorFilter(accent)
            ivCheck.visibility = View.VISIBLE
        }

        val lp = (row.layoutParams as LinearLayout.LayoutParams).apply {
            bottomMargin = (8 * density).toInt()
        }
        row.layoutParams = lp

        row.setOnClickListener {
            onClick()
            if (dismissOnOptionClick && !keepOpen) dismiss()
        }
        contentLayout.addView(row)
        return this
    }

    fun addToggleOption(
        title: CharSequence,
        subtitle: CharSequence? = null,
        iconRes: Int? = null,
        initialChecked: Boolean,
        onToggle: (Boolean) -> Unit
    ): OneUiBottomSheet {
        val row = inflater.inflate(R.layout.item_sheet_option, contentLayout, false)
        val ivIcon = row.findViewById<ImageView>(R.id.ivOptionIcon)
        val tvTitle = row.findViewById<TextView>(R.id.tvOptionTitle)
        val tvSubtitle = row.findViewById<TextView>(R.id.tvOptionSubtitle)
        val toggle = row.findViewById<Switch>(R.id.switchOption)

        val primaryText = ContextCompat.getColor(
            context,
            if (darkSurface) R.color.player_text_primary else R.color.text_primary
        )
        val secondaryText = ContextCompat.getColor(
            context,
            if (darkSurface) R.color.player_text_secondary else R.color.text_secondary
        )

        if (darkSurface) row.setBackgroundResource(R.drawable.bg_player_pill)

        tvTitle.text = title
        tvTitle.setTextColor(primaryText)
        if (!subtitle.isNullOrBlank()) {
            tvSubtitle.text = subtitle
            tvSubtitle.setTextColor(secondaryText)
            tvSubtitle.visibility = View.VISIBLE
        }
        if (iconRes != null) {
            ivIcon.setImageResource(iconRes)
            ivIcon.setColorFilter(primaryText)
            ivIcon.visibility = View.VISIBLE
        }
        toggle.isChecked = initialChecked
        toggle.visibility = View.VISIBLE

        val lp = (row.layoutParams as LinearLayout.LayoutParams).apply {
            bottomMargin = (8 * density).toInt()
        }
        row.layoutParams = lp

        row.setOnClickListener {
            val next = !toggle.isChecked
            toggle.isChecked = next
            onToggle(next)
        }
        contentLayout.addView(row)
        return this
    }

    fun addInfoRow(label: CharSequence, value: CharSequence): OneUiBottomSheet {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
        }
        val tvLabel = TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (darkSurface) R.color.player_text_secondary else R.color.text_secondary
                )
            )
        }
        val tvValue = TextView(context).apply {
            text = value
            textSize = 14f
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (darkSurface) R.color.player_text_primary else R.color.text_primary
                )
            )
            setPadding(0, (2 * density).toInt(), 0, 0)
        }
        row.addView(tvLabel)
        row.addView(tvValue)
        contentLayout.addView(row)
        return this
    }

    fun clearContent(): OneUiBottomSheet {
        contentLayout.removeAllViews()
        return this
    }

    fun updateSubtitle(subtitle: CharSequence?): OneUiBottomSheet {
        if (!subtitle.isNullOrBlank()) {
            tvSubtitle.text = subtitle
            tvSubtitle.visibility = View.VISIBLE
        } else {
            tvSubtitle.visibility = View.GONE
        }
        return this
    }

    fun addQueueRow(
        title: CharSequence,
        subtitle: CharSequence?,
        selected: Boolean,
        canMoveUp: Boolean,
        canMoveDown: Boolean,
        onSelect: () -> Unit,
        onMoveUp: () -> Unit,
        onMoveDown: () -> Unit,
        onRemove: () -> Unit
    ): OneUiBottomSheet {
        val row = inflater.inflate(R.layout.item_queue_option, contentLayout, false)
        val ivIcon = row.findViewById<ImageView>(R.id.ivQueueIcon)
        val tvTitle = row.findViewById<TextView>(R.id.tvQueueTitle)
        val tvSub = row.findViewById<TextView>(R.id.tvQueueSubtitle)
        val btnUp = row.findViewById<ImageButton>(R.id.btnQueueMoveUp)
        val btnDown = row.findViewById<ImageButton>(R.id.btnQueueMoveDown)
        val btnRemove = row.findViewById<ImageButton>(R.id.btnQueueRemove)

        val accent = ContextCompat.getColor(context, R.color.accent_primary)
        val primaryText = ContextCompat.getColor(
            context,
            if (darkSurface) R.color.player_text_primary else R.color.text_primary
        )
        val secondaryText = ContextCompat.getColor(
            context,
            if (darkSurface) R.color.player_text_secondary else R.color.text_secondary
        )

        row.setBackgroundResource(
            when {
                darkSurface && selected -> R.drawable.bg_player_pill_active
                darkSurface -> R.drawable.bg_player_pill
                selected -> R.drawable.bg_selected_card
                else -> R.drawable.bg_list_item
            }
        )
        ivIcon.setImageResource(if (selected) R.drawable.ic_play else R.drawable.ic_play_film)
        ivIcon.setColorFilter(if (selected) accent else primaryText)
        tvTitle.text = title
        tvTitle.setTextColor(if (selected) accent else primaryText)
        if (!subtitle.isNullOrBlank()) {
            tvSub.text = subtitle
            tvSub.setTextColor(secondaryText)
            tvSub.visibility = View.VISIBLE
        }

        btnUp.isEnabled = canMoveUp
        btnUp.alpha = if (canMoveUp) 1f else 0.3f
        btnUp.setOnClickListener { onMoveUp() }

        btnDown.isEnabled = canMoveDown
        btnDown.alpha = if (canMoveDown) 1f else 0.3f
        btnDown.setOnClickListener { onMoveDown() }

        btnRemove.setOnClickListener { onRemove() }

        val lp = (row.layoutParams as LinearLayout.LayoutParams).apply {
            bottomMargin = (8 * density).toInt()
        }
        row.layoutParams = lp

        row.setOnClickListener {
            onSelect()
            dismiss()
        }
        contentLayout.addView(row)
        return this
    }

    fun show() {
        dialog.show()
    }

    fun dismiss() {
        runCatching { dialog.dismiss() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachSwipeToDismiss() {
        var downY = 0f
        var dragging = false
        val dismissThresholdPx = 110f * density

        val touchListener = View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downY
                    if (dy > 0f) {
                        dragging = true
                        container.translationY = dy
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging && container.translationY > dismissThresholdPx) {
                        container.animate()
                            .translationY(container.height.toFloat().coerceAtLeast(300f))
                            .setDuration(150L)
                            .withEndAction { dismiss() }
                            .start()
                    } else {
                        container.animate().translationY(0f).setDuration(150L).start()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
        rootView.findViewById<View>(R.id.sheetHandle).setOnTouchListener(touchListener)
        tvTitle.setOnTouchListener(touchListener)
    }
}
