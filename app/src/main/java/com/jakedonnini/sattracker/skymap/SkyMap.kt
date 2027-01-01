package com.jakedonnini.sattracker.skymap

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A bright source seen repeatedly at the same place, in the gyro (game rotation) frame: its
 * "up" is true up, its azimuth zero is arbitrary (design doc §6.2b). Directions are a running
 * mean of unit vectors. A landmark covers a short time span only, because stars, the Sun and
 * the Moon drift ~0.25°/min across the sky; a long-unseen source starts a new landmark.
 */
class Landmark(e: Double, n: Double, u: Double, val disc: Boolean, var peak: Int, nowMillis: Long) {
    private var se = e
    private var sn = n
    private var su = u
    var sightings = 1
        private set
    val firstSeenMillis = nowMillis
    var lastSeenMillis = nowMillis
        private set

    val e: Double get() = se / norm
    val n: Double get() = sn / norm
    val u: Double get() = su / norm
    private val norm: Double get() = sqrt(se * se + sn * sn + su * su)
    val azDeg: Double get() = (Math.toDegrees(atan2(e, n)) + 360) % 360
    val elDeg: Double get() = Math.toDegrees(asin(u.coerceIn(-1.0, 1.0)))
    /** Mid-time of the sightings: when to evaluate the catalog for this landmark. */
    val timeMillis: Long get() = (firstSeenMillis + lastSeenMillis) / 2

    fun add(e: Double, n: Double, u: Double, peak: Int, nowMillis: Long) {
        se += e; sn += n; su += u
        sightings++
        this.peak = max(this.peak, peak)
        lastSeenMillis = nowMillis
    }

    fun cosAngleTo(e: Double, n: Double, u: Double): Double = this.e * e + this.n * n + this.u * u
}

/** Landmarks accumulated from detections; not thread-safe (owned by the analysis thread). */
class SkyMap {
    val landmarks = ArrayList<Landmark>()

    /** Adds one detection (unit vector in the gyro frame), merging with a nearby recent landmark. */
    fun addSighting(e: Double, n: Double, u: Double, disc: Boolean, peak: Int, nowMillis: Long) {
        if (Math.toDegrees(asin(u.coerceIn(-1.0, 1.0))) < MIN_ELEVATION_DEG) return
        val cosMerge = cos(Math.toRadians(if (disc) DISC_MERGE_DEG else POINT_MERGE_DEG))
        var best: Landmark? = null
        var bestCos = cosMerge
        for (l in landmarks) {
            if (l.disc != disc || nowMillis - l.lastSeenMillis > CONTINUITY_MS || nowMillis - l.firstSeenMillis > MAX_SPAN_MS) continue
            val c = l.cosAngleTo(e, n, u)
            if (c > bestCos) { bestCos = c; best = l }
        }
        if (best != null) best.add(e, n, u, peak, nowMillis) else landmarks.add(Landmark(e, n, u, disc, peak, nowMillis))
        if (landmarks.size > MAX_LANDMARKS) landmarks.removeAll { it.sightings < MIN_SIGHTINGS && nowMillis - it.lastSeenMillis > CONTINUITY_MS }
    }

    /** Drops landmarks last seen before [cutoffMillis] (for live refinement, keep recent ones). */
    fun pruneBefore(cutoffMillis: Long) {
        landmarks.removeAll { it.lastSeenMillis < cutoffMillis }
    }

    /** Landmarks seen often enough to be real sky objects rather than noise or moving lights. */
    fun solid(): List<Landmark> = landmarks.filter { it.sightings >= (if (it.disc) MIN_SIGHTINGS_DISC else MIN_SIGHTINGS) }

    fun clear() = landmarks.clear()

    companion object {
        /** Below this the horizon (trees, buildings, lights) dominates. */
        const val MIN_ELEVATION_DEG = 5.0
        const val POINT_MERGE_DEG = 0.6
        const val DISC_MERGE_DEG = 1.5
        /** A landmark not seen for this long is closed; a new sighting starts another. */
        const val CONTINUITY_MS = 20_000L
        /** Sky objects move ~0.25°/min, so a landmark spans at most this long. */
        const val MAX_SPAN_MS = 60_000L
        const val MIN_SIGHTINGS = 3
        const val MIN_SIGHTINGS_DISC = 2
        const val MAX_LANDMARKS = 400
    }
}

/**
 * Which parts of the sky the camera has examined, as roughly equal-area cells above
 * [MIN_ELEVATION_DEG] in the gyro frame: 10° elevation bands, each split into about
 * 36·cos(elevation) azimuth cells (~170 cells). Each cell also carries an outline (vertices
 * along its edges) so the scan screen can draw it as fog.
 */
class SkyCoverage {
    val count: Int
    /** Cell centres, unit vectors. */
    val ce: DoubleArray
    val cn: DoubleArray
    val cu: DoubleArray
    /** Outline vertices of all cells, packed; cell i uses [vertexStart][i] until [vertexStart][i + 1]. */
    val ve: DoubleArray
    val vn: DoubleArray
    val vu: DoubleArray
    val vertexStart: IntArray
    /** Each cell's azimuth and elevation bounds, degrees (gyro frame). */
    val az0: DoubleArray
    val az1: DoubleArray
    val el0: DoubleArray
    val el1: DoubleArray
    /** When each cell was covered (0 = not yet). */
    val coveredAt: LongArray

    init {
        val centers = ArrayList<DoubleArray>()
        val verts = ArrayList<DoubleArray>()
        val starts = ArrayList<Int>()
        val bounds = ArrayList<DoubleArray>()
        var lo = MIN_ELEVATION_DEG
        while (lo < 90.0 - 1e-9) {
            val hi = minOf(90.0, lo + BAND_DEG)
            val nAz = max(1, (36 * cos(Math.toRadians((lo + hi) / 2))).roundToInt())
            val span = 360.0 / nAz
            val steps = max(2, ceil(span / EDGE_STEP_DEG).toInt())
            for (k in 0 until nAz) {
                val start = k * span
                centers.add(unit(start + span / 2, (lo + hi) / 2))
                bounds.add(doubleArrayOf(start, start + span, lo, hi))
                starts.add(verts.size)
                for (s in 0..steps) verts.add(unit(start + span * s / steps, lo))
                for (s in steps downTo 0) verts.add(unit(start + span * s / steps, hi))
            }
            lo = hi
        }
        count = centers.size
        ce = DoubleArray(count) { centers[it][0] }
        cn = DoubleArray(count) { centers[it][1] }
        cu = DoubleArray(count) { centers[it][2] }
        ve = DoubleArray(verts.size) { verts[it][0] }
        vn = DoubleArray(verts.size) { verts[it][1] }
        vu = DoubleArray(verts.size) { verts[it][2] }
        vertexStart = IntArray(count + 1) { if (it < count) starts[it] else verts.size }
        az0 = DoubleArray(count) { bounds[it][0] }
        az1 = DoubleArray(count) { bounds[it][1] }
        el0 = DoubleArray(count) { bounds[it][2] }
        el1 = DoubleArray(count) { bounds[it][3] }
        coveredAt = LongArray(count)
    }

    val coveredCount: Int get() = coveredAt.count { it != 0L }
    val fraction: Double get() = coveredCount.toDouble() / count

    /**
     * Marks the cells whose centre is inside the camera view: device→gyro rotation [r], and the
     * view's half-width/half-height as tangents. Returns how many cells were newly covered.
     */
    fun markView(r: FloatArray, tanHalfX: Double, tanHalfY: Double, nowMillis: Long): Int {
        var added = 0
        for (i in 0 until count) {
            if (coveredAt[i] != 0L) continue
            // Device coordinates: d = Rᵀ g.
            val dx = r[0] * ce[i] + r[3] * cn[i] + r[6] * cu[i]
            val dy = r[1] * ce[i] + r[4] * cn[i] + r[7] * cu[i]
            val dz = r[2] * ce[i] + r[5] * cn[i] + r[8] * cu[i]
            val depth = -dz
            if (depth <= 0.2) continue
            if (kotlin.math.abs(dx / depth) <= tanHalfX && kotlin.math.abs(dy / depth) <= tanHalfY) {
                coveredAt[i] = nowMillis
                added++
            }
        }
        return added
    }

    fun reset() = java.util.Arrays.fill(coveredAt, 0L)

    companion object {
        const val MIN_ELEVATION_DEG = 10.0
        const val BAND_DEG = 10.0
        const val EDGE_STEP_DEG = 10.0

        fun unit(azDeg: Double, elDeg: Double): DoubleArray {
            val az = azDeg * PI / 180
            val el = elDeg * PI / 180
            return doubleArrayOf(cos(el) * sin(az), cos(el) * cos(az), sin(el))
        }
    }
}
