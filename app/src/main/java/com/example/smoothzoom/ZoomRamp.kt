package com.example.smoothzoom

import android.graphics.Rect
import android.hardware.camera2.CaptureRequest
import android.os.Build
import kotlin.math.abs

/**
 * Applica lo zoom in modo fluido: invece di saltare subito al valore richiesto,
 * ogni frame avvicina il valore corrente a quello target con un fattore di
 * smorzamento, cosi' il movimento resta morbido anche durante la registrazione.
 */
class ZoomRamp(val minZoom: Float, val maxZoom: Float) {

    var target: Float = minZoom
        private set

    var current: Float = minZoom
        private set

    fun setTarget(z: Float) {
        target = z.coerceIn(minZoom, maxZoom)
    }

    fun scaleBy(factor: Float) = setTarget(target * factor)

    /** Imposta subito corrente e target allo stesso valore (usato nel cambio ottica). */
    fun jumpTo(z: Float) {
        val v = z.coerceIn(minZoom, maxZoom)
        current = v
        target = v
    }

    /** Avanza di un frame. Ritorna true se il valore e' cambiato. */
    fun advance(): Boolean {
        val d = target - current
        if (abs(d) < EPSILON) {
            if (current != target) {
                current = target
                return true
            }
            return false
        }
        current += d * SMOOTHING
        return true
    }

    fun applyTo(builder: CaptureRequest.Builder, activeArray: Rect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, current)
        } else {
            builder.set(CaptureRequest.SCALER_CROP_REGION, cropFor(activeArray, current))
        }
    }

    companion object {
        private const val SMOOTHING = 0.22f
        private const val EPSILON = 0.002f

        fun cropFor(activeArray: Rect, zoom: Float): Rect {
            val w = activeArray.width() / zoom
            val h = activeArray.height() / zoom
            val cx = activeArray.centerX()
            val cy = activeArray.centerY()
            val left = (cx - w / 2).toInt()
            val top = (cy - h / 2).toInt()
            return Rect(left, top, left + w.toInt(), top + h.toInt())
        }
    }
}
