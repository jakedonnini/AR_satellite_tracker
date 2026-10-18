package com.jakedonnini.sattracker.skymap

import com.jakedonnini.sattracker.sensors.RotationHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class SkyTrackingTest {

    // ---------- rotation history ----------

    private fun yawSample(h: RotationHistory, t: Long, deg: Double) {
        val a = Math.toRadians(deg) / 2
        h.add(t, cos(a), 0.0, 0.0, sin(a)) // rotation about Up
    }

    private fun yawOf(m: FloatArray) = Math.toDegrees(atan2(m[3].toDouble(), m[0].toDouble()))

    @Test
    fun `history interpolates between samples and clamps to the newest`() {
        val h = RotationHistory()
        yawSample(h, 1_000L, 10.0)
        yawSample(h, 2_000L, 20.0)
        val m = FloatArray(9)
        assertTrue(h.matrixAt(1_500L, m))
        assertEquals(15.0, yawOf(m), 0.05)
        assertTrue(h.matrixAt(9_000L, m))
        assertEquals(20.0, yawOf(m), 1e-4)
        assertFalse(h.matrixAt(500L, m)) // older than anything kept
    }

    @Test
    fun `quaternion matrix matches a plain rotation about Up`() {
        val m = FloatArray(9)
        val a = Math.toRadians(30.0) / 2
        RotationHistory.toMatrix(cos(a), 0.0, 0.0, sin(a), m)
        assertEquals(cos(Math.toRadians(30.0)), m[0].toDouble(), 1e-6)
        assertEquals(-sin(Math.toRadians(30.0)), m[1].toDouble(), 1e-6)
        assertEquals(1.0, m[8].toDouble(), 1e-6)
    }

    // ---------- live tracking ----------

    private val moon = CatalogPoint("Moon", 200.0, 30.0, true, 5.0)
    private val stars = listOf(
        CatalogPoint("Vega", 100.0, 50.0, false, 1.0),
        CatalogPoint("Altair", 130.0, 40.0, false, 1.0),
        CatalogPoint("Deneb", 80.0, 60.0, false, 1.0),
    )

    @Test
    fun `the Moon alone measures how far north has drifted`() {
        // Current yaw 40; the Moon (true az 200) is seen at gyro az 158.8, i.e. north drifted 1.2°.
        val fix = HeadingSolver.track(listOf(HeadingSolver.Sighting(158.8, 30.1, disc = true)), listOf(moon) + stars, 40.0)
        assertNotNull(fix)
        assertEquals(1.2, fix!!.correctionDeg, 1e-6)
        assertTrue(fix.hasDisc)
    }

    @Test
    fun `stars need two that agree, and a stray light is ignored`() {
        val yaw = 40.0
        val drift = -0.6
        val seen = stars.take(2).map { HeadingSolver.Sighting(it.azDeg - yaw - drift, it.elDeg, false) }
        val fix = HeadingSolver.track(seen + HeadingSolver.Sighting(55.0, 52.0, false), stars, yaw)
        assertEquals(drift, fix!!.correctionDeg, 1e-6)
        assertEquals(2, fix.matched.size)
        assertNull(HeadingSolver.track(seen.take(1), stars, yaw))
    }

    @Test
    fun `objects far from where they should be are not taken`() {
        // 10° off: beyond the gate, so no correction rather than a wrong one.
        assertNull(HeadingSolver.track(listOf(HeadingSolver.Sighting(150.0, 30.0, disc = true)), listOf(moon), 40.0))
    }

    // ---------- glare suppression ----------

    @Test
    fun `glare and lens ghosts around the Moon are not stars`() {
        val w = 800; val h = 600
        val img = ByteArray(w * h) { 15 }
        fun spot(cx: Int, cy: Int, r: Int, v: Int) {
            for (y in cy - r..cy + r) for (x in cx - r..cx + r) if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) img[y * w + x] = v.toByte()
        }
        spot(300, 250, 14, 255)     // Moon
        spot(320, 290, 2, 200)      // glare blob beside it
        spot(800 - 300, 600 - 250, 2, 180) // ghost, mirrored through the centre
        spot(650, 120, 2, 200)      // a real star elsewhere
        val blobs = BrightSourceDetector().detect(img, w, h, w)
        assertEquals(1, blobs.count { it.disc })
        val points = blobs.filter { !it.disc }
        assertEquals(1, points.size)
        assertEquals(650f, points[0].x, 1.5f)
    }
}
