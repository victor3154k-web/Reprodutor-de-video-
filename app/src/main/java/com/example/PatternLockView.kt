package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.hypot

/**
 * Componente nativo 3×3 para criação e verificação de **Padrão** no estilo One UI 6/7.
 * Insere automaticamente nós intermediários colineares via [DoubleSecurityStore.intermediateNode].
 */
internal class PatternLockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onPatternComplete: ((List<Int>) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val selectedNodes = mutableListOf<Int>()
    private var currentX = 0f
    private var currentY = 0f
    private var isDrawing = false
    private var isErrorState = false

    private val dotIdlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.text_tertiary)
    }
    private val dotActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.accent_primary)
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.accent_soft)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ContextCompat.getColor(context, R.color.accent_primary)
    }

    private val errorColor = ContextCompat.getColor(context, R.color.danger_red)
    private val accentColor = ContextCompat.getColor(context, R.color.accent_primary)
    private val accentHaloColor = ContextCompat.getColor(context, R.color.accent_soft)
    private val errorHaloColor = 0x26D93025

    init {
        isClickable = true
        contentDescription = context.getString(R.string.cd_pattern_grid)
    }

    fun clearPattern() {
        selectedNodes.clear()
        isDrawing = false
        isErrorState = false
        applyPalette()
        invalidate()
    }

    fun showError() {
        isErrorState = true
        applyPalette()
        invalidate()
        postDelayed({
            if (isErrorState) {
                clearPattern()
            }
        }, 700L)
    }

    private fun applyPalette() {
        dotActivePaint.color = if (isErrorState) errorColor else accentColor
        linePaint.color = if (isErrorState) errorColor else accentColor
        haloPaint.color = if (isErrorState) errorHaloColor else accentHaloColor
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultSize = (248 * density).toInt()
        val w = resolveSize(defaultSize, widthMeasureSpec)
        val h = resolveSize(defaultSize, heightMeasureSpec)
        val size = minOf(w, h)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return

        val dotRadius = 7.5f * density
        val haloRadius = 22f * density

        // Linhas conectando os nós
        if (selectedNodes.isNotEmpty()) {
            for (i in 0 until selectedNodes.size - 1) {
                val (x1, y1) = nodeCenter(selectedNodes[i], size)
                val (x2, y2) = nodeCenter(selectedNodes[i + 1], size)
                canvas.drawLine(x1, y1, x2, y2, linePaint)
            }
            if (isDrawing) {
                val (lastX, lastY) = nodeCenter(selectedNodes.last(), size)
                canvas.drawLine(lastX, lastY, currentX, currentY, linePaint)
            }
        }

        // Pontos 3×3
        for (index in 0..8) {
            val (cx, cy) = nodeCenter(index, size)
            val isSelected = index in selectedNodes
            if (isSelected) {
                canvas.drawCircle(cx, cy, haloRadius, haloPaint)
                canvas.drawCircle(cx, cy, dotRadius * 1.25f, dotActivePaint)
            } else {
                canvas.drawCircle(cx, cy, dotRadius, dotIdlePaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val size = minOf(width, height).toFloat()
        val hitRadius = size / 6f

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                clearPattern()
                isDrawing = true
                currentX = event.x
                currentY = event.y
                addHitNode(event.x, event.y, size, hitRadius)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDrawing) return false
                currentX = event.x
                currentY = event.y
                addHitNode(event.x, event.y, size, hitRadius)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!isDrawing) return false
                isDrawing = false
                invalidate()
                if (selectedNodes.isNotEmpty()) {
                    onPatternComplete?.invoke(selectedNodes.toList())
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun nodeCenter(index: Int, size: Float): Pair<Float, Float> {
        val step = size / 3f
        val row = index / 3
        val col = index % 3
        return (step * col + step / 2f) to (step * row + step / 2f)
    }

    private fun addHitNode(x: Float, y: Float, size: Float, hitRadius: Float) {
        for (index in 0..8) {
            val (cx, cy) = nodeCenter(index, size)
            if (hypot(x - cx, y - cy) <= hitRadius) {
                if (index in selectedNodes) return
                if (selectedNodes.isNotEmpty()) {
                    val mid = DoubleSecurityStore.intermediateNode(selectedNodes.last(), index)
                    if (mid != null && mid !in selectedNodes) {
                        selectedNodes.add(mid)
                    }
                }
                selectedNodes.add(index)
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                return
            }
        }
    }
}
