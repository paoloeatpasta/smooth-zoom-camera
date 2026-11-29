package com.example.smoothzoom

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Slider verticale sul bordo destro, pensato per essere azionato con il pollice
 * mentre si tiene il telefono con una sola mano. Lavora in "progresso" 0..1:
 * l'activity lo mappa sullo zoom equivalente in scala logaritmica, cosi' a zoom
 * bassi il controllo resta molto fine.
 */
class ZoomSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onProgressChange: ((Float) -> Unit)? = null

    private var progress = 0f

    fun setProgress(p: Float) {
        progress = p.coerceIn(0f, 1f)
        invalidate()
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val thumbRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private fun topY() = height * 0.18f
    private fun bottomY() = height * 0.82f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val top = topY()
        val bottom = bottomY()
        canvas.drawLine(cx, top, cx, bottom, trackPaint)
        val cy = bottom - progress * (bottom - top)
        canvas.drawCircle(cx, cy, 24f, thumbPaint)
        canvas.drawCircle(cx, cy, 24f, thumbRingPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val p = 1f - (event.y - topY()) / (bottomY() - topY())
                progress = p.coerceIn(0f, 1f)
                onProgressChange?.invoke(progress)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            else -> Unit
        }
        return true
    }
}
