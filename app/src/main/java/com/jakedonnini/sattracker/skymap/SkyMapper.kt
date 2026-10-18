package com.jakedonnini.sattracker.skymap

import androidx.camera.core.ImageProxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.tan

/** The gyro (game rotation) attitude at a moment, and how fast the phone is turning. */
class GyroSample(val rotation: FloatArray, val timestampNanos: Long, val rateDegPerSec: Double)

/** A landmark for drawing: gyro-frame unit vector, and the object it was identified as (if any). */
class LandmarkMark(val e: Double, val n: Double, val u: Double, val name: String?)

enum class SkyMapPhase { OFF, SCANNING, ACTIVE }

/** What the scan / mapped-heading UI shows. */
data class SkyMapState(
    val phase: SkyMapPhase = SkyMapPhase.OFF,
    val coveredFraction: Double = 0.0,
    val landmarks: List<LandmarkMark> = emptyList(),
    /** The scan's solution (identification and fit). */
    val solution: SkySolution? = null,
    /** Objects north is tied to, at their positions now (true az/el), for the overlay. */
    val references: List<CatalogPoint> = emptyList(),
    /** When the heading was last corrected from the sky (active mode), epoch millis. */
    val lastFixMillis: Long = 0L,
    /** True while the phone turns too fast for sharp frames. */
    val tooFast: Boolean = false,
    /** True when it's daylight, so only the Sun and Moon can be references. */
    val daytime: Boolean = false,
) {
    /** The scan can finish: enough of the sky seen and the heading solved. */
    val ready: Boolean get() = solution != null && coveredFraction >= SkyMapper.REQUIRED_COVERAGE
}

/**
 * The sky-map heading (design doc §6.2b), SLAM-like:
 * - **Scanning:** bright sources in camera frames become landmarks in the gyro frame while the
 *   sky coverage fills in; the [HeadingSolver] matches landmarks against the known sky to fix
 *   the gyro frame's north.
 * - **Active:** every few frames, sources near where a known object should be are taken as
 *   that object and nudge north toward it ([HeadingSolver.track]). The Sun or Moon alone is
 *   enough, so gyro drift and small jolts are corrected as long as one is in view.
 *
 * Each frame is paired with the gyro attitude at its capture time ([gyroAt]), not the latest,
 * since frames arrive tens of milliseconds late and the phone may be turning.
 *
 * Runs on the camera analysis thread ([onFrame]); publishes [state] for the UI.
 *
 * @param gyroAt gyro attitude at a camera timestamp, or null if unavailable.
 * @param gyro latest gyro attitude (fallback), or null before sensors start.
 * @param catalogAt known bright objects at a time, or null until GPS and ephemeris are ready.
 * @param fovDeg the camera's long-side field of view.
 * @param onYaw called (analysis thread) with each improved yaw while active.
 */
class SkyMapper(
    private val gyroAt: (Long) -> GyroSample?,
    private val gyro: () -> GyroSample?,
    private val catalogAt: (Long) -> SkyCatalog?,
    private val fovDeg: () -> Double?,
    private val onYaw: (Double) -> Unit,
) {
    /** Sky objects to match at a moment, plus whether it's daytime there. */
    class SkyCatalog(val points: List<CatalogPoint>, val daytime: Boolean)

    val coverage = SkyCoverage()
    private val map = SkyMap()
    private val detector = BrightSourceDetector()

    private val _state = MutableStateFlow(SkyMapState())
    val state: StateFlow<SkyMapState> = _state.asStateFlow()

    /** The screen's half-width/half-height as tangents, set by the UI: coverage = what the user saw. */
    @Volatile var viewTanHalf: DoubleArray? = null

    @Volatile var phase = SkyMapPhase.OFF
        private set

    private var luma = ByteArray(0)
    private var lastFrameNanos = 0L
    private var lastSolveMillis = 0L
    private var solution: SkySolution? = null
    /** North in use while active: true az = gyro az + yaw. */
    private var yawDeg = 0.0
    private var lastFixMillis = 0L
    /** Objects recently used for a fix (name → last used), for the overlay's reference marks. */
    private val tracked = LinkedHashMap<String, Long>()
    private var daytime = false
    private val catalogCache = HashMap<Long, SkyCatalog>()
    private val upright = FloatArray(2)
    private val device = DoubleArray(3)
    private val world = DoubleArray(3)

    fun startScan() = synchronized(this) {
        map.clear()
        coverage.reset()
        solution = null
        tracked.clear()
        catalogCache.clear()
        phase = SkyMapPhase.SCANNING
        publish(tooFast = false)
    }

    /** Ends a ready scan; returns the yaw to apply, and keeps tracking in the background. */
    fun activate(): Double? = synchronized(this) {
        val s = solution ?: return null
        yawDeg = s.yawDeg
        lastFixMillis = System.currentTimeMillis()
        tracked.clear()
        s.names.forEach { tracked[it] = lastFixMillis }
        map.clear()
        phase = SkyMapPhase.ACTIVE
        publish(tooFast = false)
        yawDeg
    }

    fun stop() = synchronized(this) {
        phase = SkyMapPhase.OFF
        solution = null
        tracked.clear()
        map.clear()
        publish(tooFast = false)
    }

    fun onFrame(image: ImageProxy) = synchronized(this) {
        val phase = phase
        if (phase == SkyMapPhase.OFF) return
        val fov = fovDeg() ?: return
        val nowNanos = System.nanoTime()
        val interval = if (phase == SkyMapPhase.SCANNING) SCAN_INTERVAL_NS else ACTIVE_INTERVAL_NS
        if (nowNanos - lastFrameNanos < interval) return
        lastFrameNanos = nowNanos
        // The attitude when this frame was exposed; the latest one is tens of ms too new.
        val sample = gyroAt(image.imageInfo.timestamp) ?: gyro() ?: return
        val now = System.currentTimeMillis()
        val tooFast = sample.rateDegPerSec > MAX_DETECT_RATE_DEG_S

        if (phase == SkyMapPhase.SCANNING && sample.rateDegPerSec <= MAX_COVERAGE_RATE_DEG_S) {
            val tan = viewTanHalf ?: defaultTan(fov)
            coverage.markView(sample.rotation, tan[0], tan[1], now)
        }
        if (!tooFast) {
            val sightings = detect(image, sample.rotation, fov)
            when (phase) {
                SkyMapPhase.SCANNING -> for (s in sightings) map.addSighting(s[0], s[1], s[2], s[3] > 0, s[4].toInt(), now)
                SkyMapPhase.ACTIVE -> track(sightings, now)
                SkyMapPhase.OFF -> Unit
            }
        }
        if (phase == SkyMapPhase.SCANNING && now - lastSolveMillis >= SCAN_SOLVE_MS) {
            lastSolveMillis = now
            solve(now)
        }
        publish(tooFast)
    }

    /** Detections as gyro-frame unit vectors: [e, n, u, disc (1/0), peak]. */
    private fun detect(image: ImageProxy, rotation: FloatArray, fov: Double): List<DoubleArray> {
        val plane = image.planes[0]
        val buf = plane.buffer
        val size = buf.remaining()
        if (luma.size < size) luma = ByteArray(size)
        buf.get(luma, 0, size)
        buf.rewind()
        val w = image.width
        val h = image.height
        val rot = image.imageInfo.rotationDegrees
        val uw = if (rot % 180 == 0) w else h
        val uh = if (rot % 180 == 0) h else w
        return detector.detect(luma, w, h, plane.rowStride, plane.pixelStride).map { b ->
            CameraRays.bufferToUpright(b.x, b.y, w, h, rot, upright)
            CameraRays.deviceDirection(upright[0], upright[1], uw, uh, fov, device)
            CameraRays.toWorld(rotation, device, world)
            doubleArrayOf(world[0], world[1], world[2], if (b.disc) 1.0 else 0.0, b.peak.toDouble())
        }
    }

    private fun solve(now: Long) {
        val found = HeadingSolver.solve(map.solid(), { t -> catalogFor(t)?.points.orEmpty() }, now)
        daytime = catalogFor(now)?.daytime ?: daytime
        if (found != null && (solution == null || found.matches.size >= solution!!.matches.size)) solution = found
    }

    /** Active mode: nudge north toward whatever known objects this frame shows. */
    private fun track(sightings: List<DoubleArray>, now: Long) {
        val catalog = catalogFor(now) ?: return
        daytime = catalog.daytime
        val obs = sightings.map {
            HeadingSolver.Sighting(
                (Math.toDegrees(atan2(it[0], it[1])) + 360) % 360,
                Math.toDegrees(asin(it[2].coerceIn(-1.0, 1.0))),
                it[3] > 0,
            )
        }
        val fix = HeadingSolver.track(obs, catalog.points, yawDeg) ?: return
        // A partial step per frame filters centroid noise while still catching up within ~1 s.
        yawDeg = HeadingSolver.wrap360(yawDeg + fix.correctionDeg * (if (fix.hasDisc) DISC_GAIN else POINT_GAIN))
        lastFixMillis = now
        fix.matched.forEach { tracked[it.name] = now }
        onYaw(yawDeg)
    }

    /** Catalog positions in 10 s buckets (objects move ≤ 0.05° in that time). */
    private fun catalogFor(t: Long): SkyCatalog? {
        val bucket = t / CATALOG_BUCKET_MS
        catalogCache[bucket]?.let { return it }
        val c = catalogAt(bucket * CATALOG_BUCKET_MS + CATALOG_BUCKET_MS / 2) ?: return null
        if (catalogCache.size > 64) catalogCache.clear()
        catalogCache[bucket] = c
        return c
    }

    private fun publish(tooFast: Boolean) {
        val now = System.currentTimeMillis()
        val s = solution
        val marks = if (phase == SkyMapPhase.SCANNING) {
            val matched = s?.matches?.associate { it.landmark to it.target.name }.orEmpty()
            map.solid().map { LandmarkMark(it.e, it.n, it.u, matched[it]) }
        } else emptyList()
        // References at their current positions (they move ~0.25°/min), recently used ones only.
        tracked.entries.removeAll { now - it.value > REFERENCE_KEEP_MS }
        val references = if (phase == SkyMapPhase.ACTIVE) {
            val names = tracked.keys
            catalogFor(now)?.points?.filter { it.name in names }.orEmpty()
        } else emptyList()
        _state.value = SkyMapState(phase, coverage.fraction, marks, s, references, lastFixMillis, tooFast, daytime)
    }

    private fun defaultTan(fov: Double): DoubleArray {
        val t = tan(Math.toRadians(fov / 2))
        return doubleArrayOf(t * 0.45, t) // portrait screen shows the full height, ~45% of the 4:3 width
    }

    companion object {
        /** ~6 frames/s while scanning, 4/s while tracking. */
        const val SCAN_INTERVAL_NS = 160_000_000L
        const val ACTIVE_INTERVAL_NS = 250_000_000L
        const val SCAN_SOLVE_MS = 1000L
        /** Faster than this, a 30 ms exposure smears stars by more than ~0.5°. */
        const val MAX_DETECT_RATE_DEG_S = 15.0
        /** Sweeping faster than this doesn't count as having looked. */
        const val MAX_COVERAGE_RATE_DEG_S = 40.0
        const val REQUIRED_COVERAGE = 0.9
        /** Share of each frame's measured error applied (Sun/Moon vs. stars). */
        const val DISC_GAIN = 0.4
        const val POINT_GAIN = 0.25
        /** A reference stays marked this long after it last helped. */
        const val REFERENCE_KEEP_MS = 60_000L
        const val CATALOG_BUCKET_MS = 10_000L
    }
}
