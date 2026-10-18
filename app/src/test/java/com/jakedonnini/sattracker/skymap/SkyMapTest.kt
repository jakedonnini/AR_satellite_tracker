package com.jakedonnini.sattracker.skymap

import com.jakedonnini.sattracker.ar.Projector
import com.jakedonnini.sattracker.camera.ZoomCrop
import com.jakedonnini.sattracker.geometry.Enu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.exp

class SkyMapTest {

    // ---------- detector ----------

    private fun sky(w: Int, h: Int, background: Int, noise: Int, seed: Long = 1): ByteArray {
        val rnd = Random(seed)
        return ByteArray(w * h) { (background + rnd.nextInt(2 * noise + 1) - noise).coerceIn(0, 255).toByte() }
    }

    private fun star(img: ByteArray, w: Int, cx: Double, cy: Double, peak: Int, sigma: Double) {
        val r = (4 * sigma).toInt() + 1
        for (y in (cy - r).toInt()..(cy + r).toInt()) for (x in (cx - r).toInt()..(cx + r).toInt()) {
            val d2 = (x + 0.5 - cx) * (x + 0.5 - cx) + (y + 0.5 - cy) * (y + 0.5 - cy)
            val add = peak * exp(-d2 / (2 * sigma * sigma))
            val i = y * w + x
            img[i] = ((img[i].toInt() and 0xFF) + add).toInt().coerceAtMost(255).toByte()
        }
    }

    private fun disc(img: ByteArray, w: Int, cx: Double, cy: Double, radius: Double, value: Int) {
        for (y in (cy - radius - 1).toInt()..(cy + radius + 1).toInt()) for (x in (cx - radius - 1).toInt()..(cx + radius + 1).toInt()) {
            val dx = x + 0.5 - cx; val dy = y + 0.5 - cy
            if (dx * dx + dy * dy <= radius * radius) img[y * w + x] = value.toByte()
        }
    }

    @Test
    fun `finds faint stars on a dark sky with sub-pixel centroids`() {
        val w = 800; val h = 600
        val img = sky(w, h, background = 18, noise = 3)
        star(img, w, 200.3, 150.7, peak = 60, sigma = 1.2)
        star(img, w, 611.8, 402.2, peak = 200, sigma = 1.5)
        val blobs = BrightSourceDetector().detect(img, w, h, rowStride = w)
        assertEquals(2, blobs.size)
        val a = blobs.minByOrNull { it.x }!!
        assertEquals(200.3, a.x.toDouble(), 0.3)
        assertEquals(150.7, a.y.toDouble(), 0.3)
        assertFalse(a.disc)
    }

    @Test
    fun `a saturated Sun on a bright day sky is one disc`() {
        val w = 800; val h = 600
        val img = sky(w, h, background = 175, noise = 4)
        disc(img, w, 420.0, 260.0, radius = 40.0, value = 255)
        val blobs = BrightSourceDetector().detect(img, w, h, rowStride = w)
        assertEquals(1, blobs.size)
        assertTrue(blobs[0].disc)
        assertEquals(420.0, blobs[0].x.toDouble(), 1.0)
        assertEquals(260.0, blobs[0].y.toDouble(), 1.0)
    }

    @Test
    fun `plain noisy sky has no detections`() {
        assertTrue(BrightSourceDetector().detect(sky(800, 600, 40, 6), 800, 600, 800).isEmpty())
    }

    // ---------- camera rays ----------

    @Test
    fun `buffer to upright inverts the zoom crop mapping`() {
        val out = FloatArray(2)
        for (rot in listOf(0, 90, 180, 270)) {
            CameraRays.bufferToUpright(
                ZoomCrop.uprightToBufferX(123f, 456f, 4032, rot),
                ZoomCrop.uprightToBufferY(123f, 456f, 3024, rot),
                4032, 3024, rot, out,
            )
            assertEquals("rot $rot", 123f, out[0], 1e-3f)
            assertEquals("rot $rot", 456f, out[1], 1e-3f)
        }
    }

    @Test
    fun `pixel ray projects back to the same pixel`() {
        // Upright 3024×4032 image shown full-screen in a 3024×4032 view: the projector's
        // focal length equals the camera's, so a ray must land on its own pixel.
        val r = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f) // upright, facing north
        val fov = 66.0
        val d = DoubleArray(3); val g = DoubleArray(3)
        CameraRays.deviceDirection(2500f, 700f, 3024, 4032, fov, d)
        CameraRays.toWorld(r, d, g)
        val p = Projector(r, 0.0, 3024f, 4032f, Projector.focalLengthPx(3024f, 4032f, fov)).project(Enu(g[0], g[1], g[2]))!!
        assertEquals(2500f, p.x, 0.01f)
        assertEquals(700f, p.y, 0.01f)
    }

    // ---------- coverage ----------

    @Test
    fun `coverage cells tile the sky above 10 degrees`() {
        val c = SkyCoverage()
        assertTrue(c.count in 150..190)
        // Phone flat, screen up: the camera (device −z) looks at the ground, covering nothing.
        val faceUp = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        assertEquals(0, SkyCoverage().markView(faceUp, 0.5, 0.5, 1))
        // Screen down: the camera looks at the zenith and covers only the top cap.
        val zenith = floatArrayOf(1f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, -1f)
        val added = c.markView(zenith, 0.5, 0.5, 1)
        assertTrue(added in 1 until c.count / 4)
        assertTrue(c.fraction > 0 && c.fraction < 0.25)
    }

    // ---------- solver ----------

    private fun target(name: String, az: Double, el: Double, disc: Boolean = false, w: Double = 1.0) =
        CatalogPoint(name, az, el, disc, w)

    /** A landmark seen 4 times at gyro az/el (unit vector), no noise. */
    private fun landmark(az: Double, el: Double, disc: Boolean = false, t: Long = 0): Landmark {
        val v = SkyCoverage.unit(az, el)
        return Landmark(v[0], v[1], v[2], disc, 200, t).also { l -> repeat(3) { l.add(v[0], v[1], v[2], 200, t) } }
    }

    private val stars = listOf(
        target("Vega", 300.0, 60.0), target("Arcturus", 250.0, 30.0), target("Altair", 160.0, 50.0),
        target("Capella", 40.0, 15.0), target("Deneb", 330.0, 75.0), target("Polaris", 0.5, 40.0),
    )

    @Test
    fun `solves the yaw from three stars despite outliers`() {
        val yaw = 37.0 // true az = gyro az + 37
        val lms = listOf("Vega", "Arcturus", "Altair").map { n -> stars.first { it.name == n } }
            .map { landmark(it.azDeg - yaw + 0.1, it.elDeg - 0.05) } +
            listOf(landmark(10.0, 22.0), landmark(200.0, 45.0)) // street light, unknown
        val s = HeadingSolver.solve(lms, { stars }, 0)
        assertNotNull(s)
        assertEquals(36.9, s!!.yawDeg, 0.2)
        assertEquals(setOf("Vega", "Arcturus", "Altair"), s.names.toSet())
        assertTrue(s.rmsDeg < 0.3)
    }

    @Test
    fun `two stars alone are not enough`() {
        val lms = listOf(landmark(300.0 - 37, 60.0), landmark(250.0 - 37, 30.0))
        assertNull(HeadingSolver.solve(lms, { stars }, 0))
    }

    @Test
    fun `the Sun alone fixes the yaw`() {
        val sun = target("Sun", 200.0, 35.0, disc = true, w = 5.0)
        val s = HeadingSolver.solve(listOf(landmark(200.0 - 123.4, 35.2, disc = true)), { listOf(sun) }, 0)
        assertEquals(123.4, s!!.yawDeg, 1e-6)
    }

    @Test
    fun `a disc at the wrong elevation is not the Sun`() {
        val sun = target("Sun", 200.0, 35.0, disc = true, w = 5.0)
        assertNull(HeadingSolver.solve(listOf(landmark(80.0, 50.0, disc = true)), { listOf(sun) }, 0))
    }

    @Test
    fun `landmark merging keeps sightings of one star together and moving lights apart`() {
        val map = SkyMap()
        val v = SkyCoverage.unit(100.0, 40.0)
        repeat(5) { map.addSighting(v[0], v[1], v[2], false, 120, it * 250L) }
        // A plane crossing 2° per sighting never stays within the merge radius.
        repeat(5) { k -> val p = SkyCoverage.unit(200.0 + 2 * k, 30.0); map.addSighting(p[0], p[1], p[2], false, 120, k * 250L) }
        assertEquals(1, map.solid().size)
        assertEquals(100.0, map.solid()[0].azDeg, 1e-6)
    }
}
