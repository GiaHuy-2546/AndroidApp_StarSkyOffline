package com.starsky.offline

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Transparent overlay for both Module 1 (Bắt sao: visible + dimmed stars)
 * and Module 2 (Tìm sao: constellation lines + directional arrow + reticle).
 */
class StarOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val brightStarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 220, 120)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val dimmedStarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 130, 180, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 100, 220, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 90, 90)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val planetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 165, 50)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val dsoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(210, 120, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val blackHolePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 70, 160)
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        pathEffect = DashPathEffect(floatArrayOf(8f, 5f), 0f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(210, 235, 255)
        textSize = 26f
    }
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(180, 255, 180)
        textSize = 32f
    }

    private var frame: SkyFrameResult? = null
    private var hudText: String = ""
    private var currentZoom: Float = 1.0f

    var onPinchZoomListener: ((scaleFactor: Float) -> Unit)? = null

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                onPinchZoomListener?.invoke(detector.scaleFactor)
                return true
            }
        }
    )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        return true
    }

    fun updateFrame(result: SkyFrameResult, pose: PhoneSkyPose, zoomRatio: Float = 1.0f, locked: Boolean = false) {
        frame = result
        currentZoom = zoomRatio
        val visibleCount = result.stars.count { !it.isDimmed }
        val dimmedCount = result.stars.size - visibleCount
        val lockTag = if (locked) " [KHÓA]" else ""
        hudText = "Az=${"%.1f".format(pose.cameraAzimuthDeg)}° Alt=${"%.1f".format(pose.cameraAltitudeDeg)}° | ${"%.1f".format(zoomRatio)}x | Sáng:$visibleCount Mờ:$dimmedCount$lockTag"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hudText.isNotEmpty()) {
            canvas.drawText(hudText, 24f, 44f, hudPaint)
        }
        val f = frame ?: return

        // Constellation lines (Module 2)
        for (line in f.constellationLines) {
            canvas.drawLine(line.u1, line.v1, line.u2, line.v2, linePaint)
        }

        // Stars (Module 1: bright vs dimmed/hidden)
        for (star in f.stars) {
            val radius = max(4f, 14f - star.gMag * 1.5f)
            val paint = if (star.isDimmed) dimmedStarPaint else brightStarPaint
            canvas.drawCircle(star.u, star.v, radius, paint)
            if (star.name.isNotEmpty() || (!star.isDimmed && star.gMag <= 3.5f)) {
                val label = if (star.name.isNotEmpty()) "${star.name} (${"%.1f".format(star.gMag)})" else "G${"%.1f".format(star.gMag)}"
                canvas.drawText(label, star.u + radius + 6f, star.v + 8f, textPaint)
            }
        }

        // Solar System (Sun, Moon, Planets) & Deep Sky Objects (Galaxies, Nebulae, Black Holes)
        for (obj in f.specialObjects) {
            when (obj.type) {
                "Hệ Mặt Trời" -> {
                    canvas.drawCircle(obj.u, obj.v, 18f, planetPaint)
                    canvas.drawCircle(obj.u, obj.v, 6f, planetPaint)
                }
                "Hố đen" -> {
                    canvas.drawCircle(obj.u, obj.v, 18f, blackHolePaint)
                    canvas.drawCircle(obj.u, obj.v, 8f, blackHolePaint)
                }
                else -> {
                    // Diamond marker for galaxies, nebulae, clusters
                    val d = 14f
                    canvas.drawLine(obj.u, obj.v - d, obj.u + d, obj.v, dsoPaint)
                    canvas.drawLine(obj.u + d, obj.v, obj.u, obj.v + d, dsoPaint)
                    canvas.drawLine(obj.u, obj.v + d, obj.u - d, obj.v, dsoPaint)
                    canvas.drawLine(obj.u - d, obj.v, obj.u, obj.v - d, dsoPaint)
                }
            }
            canvas.drawText(obj.id, obj.u + 22f, obj.v + 8f, textPaint)
        }

        // Finder guidance (Module 2)
        f.guidance?.let { g ->
            val turnDir = if (g.deltaAzimuthDeg >= 0f) "Phải ${"%.0f".format(g.deltaAzimuthDeg)}°" else "Trái ${"%.0f".format(-g.deltaAzimuthDeg)}°"
            val tiltDir = if (g.deltaAltitudeDeg >= 0f) "Lên ${"%.0f".format(g.deltaAltitudeDeg)}°" else "Xuống ${"%.0f".format(-g.deltaAltitudeDeg)}°"
            val horizonNote = if (g.isAboveHorizon) "" else " [Dưới chân trời]"
            canvas.drawText("Tìm ${g.label}: $turnDir, $tiltDir$horizonNote", 24f, 88f, targetPaint.apply { textSize = 30f; style = Paint.Style.FILL })
            targetPaint.style = Paint.Style.STROKE

            if (g.isInFrame) {
                canvas.drawCircle(g.screenU, g.screenV, 32f, targetPaint)
            } else {
                // Draw directional arrow near edge of screen pointing toward target
                val cx = width * 0.5f
                val cy = height * 0.5f
                val r = min(cx, cy) * 0.78f
                val ax = cx + r * cos(g.arrowAngleRad)
                val ay = cy + r * sin(g.arrowAngleRad)
                canvas.drawLine(cx + (r - 55f) * cos(g.arrowAngleRad), cy + (r - 55f) * sin(g.arrowAngleRad), ax, ay, targetPaint)
                canvas.drawCircle(ax, ay, 14f, targetPaint)
            }
        }
    }
}
