package com.jakedonnini.sattracker.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.jakedonnini.sattracker.skymap.LandmarkMark
import com.jakedonnini.sattracker.skymap.SkyCoverage
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Sky-scan progress (design doc §6.2b): the sky above 10° as seen from below, zenith in the
 * middle and the horizon at the rim, turned so the way the camera faces is always at the top.
 * Each coverage cell fills in as it's scanned; a ring around the edge shows the total; found
 * reference points are dots (accent for identified ones), and a small marker shows where the
 * camera points.
 */
class SkyDomeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var coverage: SkyCoverage? = null
    private var marks: List<LandmarkMark> = emptyList()
    private var cameraAzDeg = 0.0
    private var cameraElDeg = 0.0
    private var fraction = 0.0
    private var ready = false

    private val dp = resources.displayMetrics.density
    private val cellPaths = ArrayList<Path>()
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f

    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 12, 18, 28) }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(45, 255, 255, 255); strokeWidth = 1f
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(ACCENT, 150) }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(50, 255, 255, 255); strokeWidth = 4 * dp
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = ACCENT; strokeWidth = 4 * dp; strokeCap = Paint.Cap.ROUND
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val matchedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 214, 102) }
    private val cameraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 2 * dp
    }
    private val percentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 20 * dp; typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(3 * dp, 0f, 0f, Color.BLACK)
    }
    private val ring = RectF()

    fun update(coverage: SkyCoverage, marks: List<LandmarkMark>, cameraAzDeg: Double, cameraElDeg: Double, ready: Boolean) {
        if (this.coverage !== coverage) {
            this.coverage = coverage
            buildCells()
        }
        this.marks = marks
        this.cameraAzDeg = cameraAzDeg
        this.cameraElDeg = cameraElDeg
        this.fraction = coverage.fraction
        this.ready = ready
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cx = w / 2f
        cy = h / 2f
        radius = min(w, h) / 2f - 8 * dp
        buildCells()
    }

    /** Polar radius: zenith 0, the 10° edge of the scanned sky at the rim. */
    private fun r(elDeg: Double) = (radius * (90 - elDeg) / (90 - SkyCoverage.MIN_ELEVATION_DEG)).toFloat()

    private fun buildCells() {
        val c = coverage ?: return
        if (radius <= 0f) return
        cellPaths.clear()
        for (i in 0 until c.count) {
            val ro = r(c.el0[i]); val ri = r(c.el1[i])
            // Canvas angles start at 3 o'clock; azimuth starts at 12.
            val start = (c.az0[i] - 90).toFloat()
            val sweep = (c.az1[i] - c.az0[i]).toFloat()
            cellPaths += Path().apply {
                arcTo(RectF(cx - ro, cy - ro, cx + ro, cy + ro), start, sweep)
                if (ri < 0.5f) lineTo(cx, cy) else arcTo(RectF(cx - ri, cy - ri, cx + ri, cy + ri), start + sweep, -sweep)
                close()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val c = coverage ?: return
        canvas.drawCircle(cx, cy, radius, discPaint)

        // Sky, turned so the camera's direction is at the top.
        canvas.save()
        canvas.rotate((-cameraAzDeg).toFloat(), cx, cy)
        for (i in cellPaths.indices) {
            if (c.coveredAt[i] != 0L) canvas.drawPath(cellPaths[i], fillPaint)
            canvas.drawPath(cellPaths[i], gridPaint)
        }
        for (m in marks) {
            val el = Math.toDegrees(asin(m.u.coerceIn(-1.0, 1.0)))
            if (el < SkyCoverage.MIN_ELEVATION_DEG) continue
            val az = Math.toRadians(Math.toDegrees(atan2(m.e, m.n)))
            val rr = r(el)
            val x = cx + rr * sin(az).toFloat()
            val y = cy - rr * cos(az).toFloat()
            canvas.drawCircle(x, y, (if (m.name != null) 3.5f else 2f) * dp, if (m.name != null) matchedPaint else markPaint)
        }
        canvas.restore()

        // Where the camera points: always straight up the dome, at its elevation.
        val camR = r(cameraElDeg.coerceIn(SkyCoverage.MIN_ELEVATION_DEG - 5, 90.0))
        canvas.drawCircle(cx, cy - camR, 6 * dp, cameraPaint)

        // Progress ring.
        ring.set(cx - radius - 4 * dp, cy - radius - 4 * dp, cx + radius + 4 * dp, cy + radius + 4 * dp)
        canvas.drawArc(ring, 0f, 360f, false, trackPaint)
        canvas.drawArc(ring, -90f, (360 * fraction).toFloat(), false, progressPaint)
        val label = if (ready) "Ready" else "%d%%".format((100 * fraction).toInt())
        canvas.drawText(label, cx, cy + percentPaint.textSize / 3, percentPaint)
    }

    companion object {
        /** Sky-map accent (also the scan fog's cleared-edge colour). */
        val ACCENT = Color.rgb(90, 200, 250)

        private fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    }
}
