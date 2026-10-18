package com.jakedonnini.sattracker.skymap

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A known sky object at a moment, true azimuth/elevation. */
class CatalogPoint(val name: String, val azDeg: Double, val elDeg: Double, val disc: Boolean, val weight: Double)

class Match(val landmark: Landmark, val target: CatalogPoint, val residualDeg: Double)

/**
 * The gyro frame's true-north offset: true azimuth = gyro azimuth + [yawDeg]. [matches] are the
 * landmarks identified with known objects; [rmsDeg] their scatter after the fit.
 */
class SkySolution(val yawDeg: Double, val matches: List<Match>, val rmsDeg: Double, val solvedAtMillis: Long) {
    val names: List<String> get() = matches.map { it.target.name }.distinct()
}

/**
 * Identifies landmarks with catalog objects and solves the one unknown, the gyro frame's yaw
 * (design doc §6.2b). Elevation is already known from gravity, so a landmark can only be an
 * object at the same elevation, and every such pairing proposes a yaw. Each proposal is scored
 * by how many landmarks then land on a catalog object of the same kind; the best is refined by
 * a weighted circular mean and accepted only with enough independent evidence:
 * the Sun or Moon (unmistakable), or at least three point sources spread across the sky.
 * Moving lights (aircraft, satellites) never accumulate into landmarks, and stray lights don't
 * agree on a yaw, so they fall out as outliers. Pure.
 */
object HeadingSolver {
    const val MAX_ELEVATION_GAP_DEG = 1.5
    const val MATCH_DEG = 0.8
    const val MIN_POINT_MATCHES = 3
    const val MIN_POINT_SPREAD_DEG = 30.0

    /** [catalogAt] gives catalog positions at a time; landmarks are matched at their own times. */
    fun solve(landmarks: List<Landmark>, catalogAt: (Long) -> List<CatalogPoint>, nowMillis: Long): SkySolution? {
        if (landmarks.isEmpty()) return null
        val catalogs = landmarks.map { catalogAt(it.timeMillis) }

        var best: Evaluation? = null
        for ((i, l) in landmarks.withIndex()) {
            for (t in catalogs[i]) {
                if (t.disc != l.disc || abs(t.elDeg - l.elDeg) > MAX_ELEVATION_GAP_DEG) continue
                val e = evaluate(wrap360(t.azDeg - l.azDeg), landmarks, catalogs)
                if (best == null || e.betterThan(best)) best = e
            }
        }
        val first = best ?: return null
        // Refine: weighted circular mean of the inliers' implied yaws, then re-score once.
        var s = 0.0
        var c = 0.0
        for (m in first.matches) {
            val w = m.target.weight * cos(Math.toRadians(m.landmark.elDeg))
            val y = Math.toRadians(m.target.azDeg - m.landmark.azDeg)
            s += w * sin(y); c += w * cos(y)
        }
        val refined = evaluate(wrap360(Math.toDegrees(atan2(s, c))), landmarks, catalogs)
        val result = if (refined.betterThan(first) || refined.score == first.score) refined else first
        if (!result.sufficient()) return null
        return SkySolution(result.yaw, result.matches, result.rms(), nowMillis)
    }

    private class Evaluation(val yaw: Double, val matches: List<Match>) {
        val score: Double = matches.sumOf { it.target.weight }
        fun rms() = sqrt(matches.sumOf { it.residualDeg * it.residualDeg } / matches.size.coerceAtLeast(1))
        fun betterThan(o: Evaluation) = score > o.score + 1e-9 || (abs(score - o.score) <= 1e-9 && rms() < o.rms())

        fun sufficient(): Boolean {
            if (matches.any { it.target.disc }) return true
            val points = matches.filter { !it.target.disc }
            if (points.size < MIN_POINT_MATCHES) return false
            // Spread: the widest azimuth gap between matched points must leave ≥ the minimum span.
            val az = points.map { it.target.azDeg }.sorted()
            var maxGap = 360 - (az.last() - az.first())
            for (k in 1 until az.size) maxGap = maxOf(maxGap, az[k] - az[k - 1])
            return 360 - maxGap >= MIN_POINT_SPREAD_DEG
        }
    }

    private fun evaluate(yaw: Double, landmarks: List<Landmark>, catalogs: List<List<CatalogPoint>>): Evaluation {
        val cosMatch = cos(Math.toRadians(MATCH_DEG))
        val used = HashSet<String>()
        val matches = ArrayList<Match>()
        // Brightest landmarks claim targets first.
        val order = landmarks.indices.sortedByDescending { landmarks[it].peak * landmarks[it].sightings }
        for (i in order) {
            val l = landmarks[i]
            val az = Math.toRadians(l.azDeg + yaw)
            val el = Math.toRadians(l.elDeg)
            val le = cos(el) * sin(az); val ln = cos(el) * cos(az); val lu = sin(el)
            var bestT: CatalogPoint? = null
            var bestCos = cosMatch
            for (t in catalogs[i]) {
                if (t.disc != l.disc || t.name in used) continue
                val ta = Math.toRadians(t.azDeg); val te = Math.toRadians(t.elDeg)
                val c = le * cos(te) * sin(ta) + ln * cos(te) * cos(ta) + lu * sin(te)
                if (c > bestCos) { bestCos = c; bestT = t }
            }
            if (bestT != null) {
                used += bestT.name
                matches += Match(l, bestT, Math.toDegrees(kotlin.math.acos(bestCos.coerceIn(-1.0, 1.0))))
            }
        }
        return Evaluation(yaw, matches)
    }

    fun wrap360(a: Double) = ((a % 360) + 360) % 360
    fun wrap180(a: Double) = ((a % 360) + 540) % 360 - 180

    // ---- Live tracking once the map is in use ----

    const val TRACK_GATE_DISC_DEG = 3.0
    const val TRACK_GATE_POINT_DEG = 1.5
    /** Point matches must agree this closely (deg) with their median to count. */
    const val TRACK_AGREE_DEG = 0.7
    const val MIN_TRACK_POINTS = 2

    /** One detection in a camera frame, in the gyro frame. */
    class Sighting(val azDeg: Double, val elDeg: Double, val disc: Boolean)

    /** How far north is off by this frame's evidence: true az = gyro az + yaw + [correctionDeg]. */
    class Track(val correctionDeg: Double, val matched: List<CatalogPoint>, val hasDisc: Boolean)

    /**
     * Frame-by-frame correction of a known [yawDeg] (design doc §6.2b): each sighting near where
     * a catalog object should appear with the current yaw is taken as that object, and the
     * azimuth residuals say how far north has drifted. Needs the Sun or Moon, or at least two
     * point sources that agree (one stray light can't move north). Returns null without evidence.
     */
    fun track(sightings: List<Sighting>, catalog: List<CatalogPoint>, yawDeg: Double): Track? {
        val discRes = ArrayList<Pair<Double, CatalogPoint>>()
        val pointRes = ArrayList<Pair<Double, CatalogPoint>>()
        for (s in sightings) {
            val gate = if (s.disc) TRACK_GATE_DISC_DEG else TRACK_GATE_POINT_DEG
            var best: CatalogPoint? = null
            var bestSep = Double.MAX_VALUE
            var bestRes = 0.0
            for (t in catalog) {
                if (t.disc != s.disc || abs(t.elDeg - s.elDeg) > gate) continue
                val res = wrap180(t.azDeg - (s.azDeg + yawDeg))
                val sep = kotlin.math.hypot(res * cos(Math.toRadians(t.elDeg)), t.elDeg - s.elDeg)
                if (sep <= gate && sep < bestSep) { bestSep = sep; best = t; bestRes = res }
            }
            if (best != null) (if (s.disc) discRes else pointRes) += bestRes to best
        }
        if (discRes.isNotEmpty()) {
            // The Sun or Moon is unambiguous: use it (all disc sightings, averaged).
            return Track(discRes.map { it.first }.average(), discRes.map { it.second }.distinct(), hasDisc = true)
        }
        if (pointRes.size < MIN_TRACK_POINTS) return null
        val median = pointRes.map { it.first }.sorted()[pointRes.size / 2]
        val agree = pointRes.filter { abs(it.first - median) <= TRACK_AGREE_DEG }
        if (agree.size < MIN_TRACK_POINTS) return null
        return Track(agree.map { it.first }.average(), agree.map { it.second }.distinct(), hasDisc = false)
    }
}
