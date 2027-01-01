package com.jakedonnini.sattracker.skymap

import com.jakedonnini.sattracker.ar.Projector
import com.jakedonnini.sattracker.camera.ZoomCrop
import com.jakedonnini.sattracker.geometry.Enu
import com.jakedonnini.sattracker.geometry.SkyMath
import com.jakedonnini.sattracker.sensors.HeadingFusion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Detector → camera rays → sky map → solver on synthetic camera frames, with the same image
 * rotation a portrait Pixel delivers (landscape buffer, rotationDegrees = 90). Proves the
 * conventions line up end to end: the solved yaw is the one the stars were placed with.
 */
class SkyMapPipelineTest {

    /** Device→world rotation: portrait phone, camera at [az]/[el] (same helper as HeadingFusionTest). */
    private fun pose(az: Double, el: Double): FloatArray {
        val upright = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, -1.0), doubleArrayOf(0.0, 1.0, 0.0))
        val t = Math.toRadians(el)
        val tilt = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, cos(t), -sin(t)), doubleArrayOf(0.0, sin(t), cos(t)))
        val y = Math.toRadians(-az)
        val yaw = arrayOf(doubleArrayOf(cos(y), -sin(y), 0.0), doubleArrayOf(sin(y), cos(y), 0.0), doubleArrayOf(0.0, 0.0, 1.0))
        val r = mul(yaw, mul(upright, tilt))
        return FloatArray(9) { r[it / 3][it % 3].toFloat() }
    }

    private fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>) =
        Array(3) { i -> DoubleArray(3) { j -> (0 until 3).sumOf { a[i][it] * b[it][j] } } }

    private val bufW = 800
    private val bufH = 600
    private val rotation = 90
    private val fov = 66.0

    /** Renders gyro-frame directions as stars into a landscape buffer for camera pose [rGame]. */
    private fun frame(rGame: FloatArray, dirs: List<DoubleArray>): ByteArray {
        val img = ByteArray(bufW * bufH) { 15 }
        val uw = bufH; val uh = bufW // upright portrait
        val proj = Projector(rGame, 0.0, uw.toFloat(), uh.toFloat(), Projector.focalLengthPx(uw.toFloat(), uh.toFloat(), fov))
        for (d in dirs) {
            val p = proj.project(Enu(d[0], d[1], d[2])) ?: continue
            val (bx, by) = ZoomCrop.uprightToBuffer(p.x, p.y, bufW, bufH, rotation)
            for (y in (by - 5).toInt()..(by + 5).toInt()) for (x in (bx - 5).toInt()..(bx + 5).toInt()) {
                if (x !in 0 until bufW || y !in 0 until bufH) continue
                val d2 = (x + 0.5 - bx) * (x + 0.5 - bx) + (y + 0.5 - by) * (y + 0.5 - by)
                val v = (img[y * bufW + x].toInt() and 0xFF) + 220 * exp(-d2 / 2.0)
                img[y * bufW + x] = v.toInt().coerceAtMost(255).toByte()
            }
        }
        return img
    }

    @Test
    fun `stars in camera frames solve the gyro frame's north`() {
        val yaw = 50.0 // true az = gyro az + 50
        val catalog = listOf(
            CatalogPoint("A", 95.0, 42.0, false, 1.0),
            CatalogPoint("B", 70.0, 55.0, false, 1.0),
            CatalogPoint("C", 60.0, 30.0, false, 1.0),
            CatalogPoint("Far", 250.0, 40.0, false, 1.0),
        )
        // Where they appear in the gyro frame.
        val gyroDirs = catalog.map { SkyCoverage.unit(it.azDeg - yaw, it.elDeg) }
        val camera = pose(az = 30.0, el = 42.0) // gyro-frame pointing that sees A, B and C

        val detector = BrightSourceDetector()
        val map = SkyMap()
        val up = FloatArray(2); val dev = DoubleArray(3); val w = DoubleArray(3)
        repeat(4) { k ->
            val img = frame(camera, gyroDirs)
            for (b in detector.detect(img, bufW, bufH, bufW)) {
                CameraRays.bufferToUpright(b.x, b.y, bufW, bufH, rotation, up)
                CameraRays.deviceDirection(up[0], up[1], bufH, bufW, fov, dev)
                CameraRays.toWorld(camera, dev, w)
                map.addSighting(w[0], w[1], w[2], b.disc, b.peak, k * 200L)
            }
        }
        assertEquals(3, map.solid().size)
        val s = HeadingSolver.solve(map.solid(), { catalog }, 1000)
        assertNotNull(s)
        assertEquals(yaw, s!!.yawDeg, 0.1)
        assertEquals(setOf("A", "B", "C"), s.names.toSet())
    }

    @Test
    fun `applying the solved yaw makes the fused heading true`() {
        // The conversion AttitudeTracker.useSkyMap does: Δ = yaw + offset − declination.
        val fusion = HeadingFusion()
        val game = pose(az = 10.0, el = 30.0)       // gyro azimuth of the camera: 10°
        var t = 0L
        repeat(100) { fusion.onAbsolute(pose(80.0, 30.0), game, t, com.jakedonnini.sattracker.sensors.FieldQuality.CLEAN); t += 20_000_000L }
        val yaw = 123.0
        val declination = -12.0
        fusion.align(yaw + fusion.offsetDeg!! - declination)
        // Fused is magnetic; true = magnetic + declination = gyro az + yaw.
        val magneticAz = SkyMath.toAzEl(SkyMath.cameraBoresight(fusion.fuse(game)!!)).azimuthDeg
        assertEquals((10.0 + yaw) % 360, (magneticAz + declination + 360) % 360, 1e-3)
    }
}
