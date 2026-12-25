package com.example

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

/**
 * Cadeado vetorial animado com anel de progresso circular em tempo real (estilo One UI 6/7):
 * - Modo [Mode.LOCKED_COUNTDOWN]: anel vermelho/coral esvaziando ao vivo + cadeado fechado.
 * - Modo [Mode.UNLOCK_OPEN_ANIM]: transição suave para verde, alça do cadeado subindo e
 *   abrindo com efeito elástico + halo pulsante e anel de 3 segundos ao liberar o acesso.
 */
class AnimatedPadlockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode {
        LOCKED_COUNTDOWN,
        UNLOCK_OPEN_ANIM
    }

    private var mode: Mode = Mode.LOCKED_COUNTDOWN
    private var ringProgress: Float = 1f
    private var openFraction: Float = 0f
    private var pulseFraction: Float = 0f

    private var openAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    private val dangerColor = ContextCompat.getColor(context, R.color.danger_red)
    private val dangerSoft = ContextCompat.getColor(context, R.color.danger_soft)
    private val successColor = ContextCompat.getColor(context, R.color.success_green)
    private val successSoft = ContextCompat.getColor(context, R.color.success_soft)
    private val trackColor = ContextCompat.getColor(context, R.color.stroke_subtle)

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = trackColor
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val lockBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val lockShacklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val keyholePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.surface_card)
    }

    private val arcRect = RectF()
    private val bodyRect = RectF()
    private val shacklePath = Path()

    /**
     * Atualiza o estado de bloqueio com o progresso restante entre 0f e 1f.
     */
    fun showLockedCountdown(progress: Float) {
        if (mode != Mode.LOCKED_COUNTDOWN) {
            cancelAnimations()
            mode = Mode.LOCKED_COUNTDOWN
            openFraction = 0f
            pulseFraction = 0f
        }
        ringProgress = progress.coerceIn(0f, 1f)
        contentDescription = context.getString(R.string.cd_lockout_padlock_closed)
        invalidate()
    }

    /**
     * Executa a animação visual de cadeado abrindo e mantém o estado aberto com anel
     * durante toda a janela de liberação (padrão: 3 segundos).
     */
    fun startOpenAnimation(durationMs: Long = UNLOCK_ANIM_DURATION_MS) {
        cancelAnimations()
        mode = Mode.UNLOCK_OPEN_ANIM
        ringProgress = 0f
        openFraction = 0f
        pulseFraction = 0f
        contentDescription = context.getString(R.string.cd_lockout_padlock_open)

        openAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = 700L.coerceAtMost(durationMs)
            interpolator = OvershootInterpolator(1.35f)
            addUpdateListener { anim ->
                openFraction = anim.animatedValue as Float
                invalidate()
            }
            start()
        }

        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = 950L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                pulseFraction = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun updateOpenProgress(progress: Float) {
        if (mode == Mode.UNLOCK_OPEN_ANIM) {
            ringProgress = progress.coerceIn(0f, 1f)
            invalidate()
        }
    }

    fun cancelAnimations() {
        openAnimator?.cancel()
        openAnimator = null
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    override fun onDetachedFromWindow() {
        cancelAnimations()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val minDim = minOf(w, h)
        val ringStroke = (minDim * 0.068f).coerceAtLeast(6f)
        val ringRadius = (minDim / 2f) - ringStroke - (minDim * 0.04f)
        val haloRadius = ringRadius - ringStroke * 1.15f

        val colorMix = if (mode == Mode.UNLOCK_OPEN_ANIM) openFraction.coerceIn(0f, 1f) else 0f
        val activeColor = ColorUtils.blendARGB(dangerColor, successColor, colorMix)
        val activeHalo = ColorUtils.blendARGB(dangerSoft, successSoft, colorMix)

        // Onda externa pulsante ao abrir o cadeado
        if (mode == Mode.UNLOCK_OPEN_ANIM && pulseFraction > 0f) {
            val waveRadius = ringRadius + pulseFraction * (minDim * 0.09f)
            val waveAlpha = ((1f - pulseFraction) * 110f).toInt().coerceIn(0, 255)
            pulsePaint.strokeWidth = ringStroke * 0.45f
            pulsePaint.color = ColorUtils.setAlphaComponent(successColor, waveAlpha)
            canvas.drawCircle(cx, cy, waveRadius, pulsePaint)
        }

        // Fundo suave circular
        haloPaint.color = activeHalo
        canvas.drawCircle(cx, cy, haloRadius, haloPaint)

        // Trilha circular + arco de progresso ao vivo
        arcRect.set(cx - ringRadius, cy - ringRadius, cx + ringRadius, cy + ringRadius)
        trackPaint.strokeWidth = ringStroke
        canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)

        progressPaint.strokeWidth = ringStroke
        progressPaint.color = activeColor
        val sweep = (360f * ringProgress).coerceIn(0f, 360f)
        if (sweep > 0.5f) {
            canvas.drawArc(arcRect, -90f, sweep, false, progressPaint)
        }

        // Desenho do cadeado central (escala sutil de abertura)
        val scaleBoost = if (mode == Mode.UNLOCK_OPEN_ANIM) {
            1f + 0.10f * openFraction
        } else {
            1f
        }
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(scaleBoost, scaleBoost)

        val unit = minDim * 0.01f
        val bodyW = 30f * unit
        val bodyH = 22f * unit
        val bodyTop = -1f * unit
        val bodyBottom = bodyTop + bodyH
        val bodyCorner = 5f * unit

        val shackleRadius = 9.2f * unit
        val shackleStroke = 4.4f * unit
        val shackleBaseY = bodyTop + 2f * unit
        val liftY = if (mode == Mode.UNLOCK_OPEN_ANIM) 8.5f * unit * openFraction else 0f
        val swingAngle = if (mode == Mode.UNLOCK_OPEN_ANIM) -28f * openFraction else 0f

        // Alça (shackle): pivô na perna direita para abrir de forma natural
        lockShacklePaint.color = activeColor
        lockShacklePaint.strokeWidth = shackleStroke

        canvas.save()
        if (mode == Mode.UNLOCK_OPEN_ANIM) {
            canvas.rotate(swingAngle, shackleRadius, shackleBaseY - liftY)
            canvas.translate(0f, -liftY)
        }
        shacklePath.reset()
        val archCenterY = shackleBaseY - 7.5f * unit
        shacklePath.moveTo(-shackleRadius, shackleBaseY)
        shacklePath.lineTo(-shackleRadius, archCenterY)
        shacklePath.cubicTo(
            -shackleRadius, archCenterY - shackleRadius * 1.15f,
            shackleRadius, archCenterY - shackleRadius * 1.15f,
            shackleRadius, archCenterY
        )
        shacklePath.lineTo(shackleRadius, shackleBaseY)
        canvas.drawPath(shacklePath, lockShacklePaint)
        canvas.restore()

        // Corpo do cadeado
        lockBodyPaint.color = activeColor
        bodyRect.set(-bodyW / 2f, bodyTop, bodyW / 2f, bodyBottom)
        canvas.drawRoundRect(bodyRect, bodyCorner, bodyCorner, lockBodyPaint)

        // Buraco da fechadura
        val keyCenterY = bodyTop + bodyH * 0.44f
        val keyRadius = 3.1f * unit
        canvas.drawCircle(0f, keyCenterY, keyRadius, keyholePaint)
        canvas.drawRoundRect(
            -1.7f * unit,
            keyCenterY + keyRadius * 0.35f,
            1.7f * unit,
            keyCenterY + 6.4f * unit,
            1.2f * unit,
            1.2f * unit,
            keyholePaint
        )

        canvas.restore()
    }

    companion object {
        const val UNLOCK_ANIM_DURATION_MS = 3_000L
    }
}
