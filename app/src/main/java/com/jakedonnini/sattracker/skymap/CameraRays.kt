package com.jakedonnini.sattracker.skymap

import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Camera pixel → sky direction, the inverse of [com.jakedonnini.sattracker.ar.Projector] for the
 * full 4:3 analysis image (design doc §6.2b). Same pinhole model: in the upright (portrait) image
 * the long side spans the sensor's long-side FOV, device x = right, y = up, camera along −z.
 */
object CameraRays {

    /** Buffer pixel (as delivered, before rotation) → upright portrait pixel, into [out] (x, y). */
    fun bufferToUpright(bx: Float, by: Float, bufW: Int, bufH: Int, rotationDegrees: Int, out: FloatArray) {
        when (((rotationDegrees % 360) + 360) % 360) {
            90 -> { out[0] = bufH - by; out[1] = bx }
            180 -> { out[0] = bufW - bx; out[1] = bufH - by }
            270 -> { out[0] = by; out[1] = bufW - bx }
            else -> { out[0] = bx; out[1] = by }
        }
    }

    /**
     * Unit direction in the device frame for upright pixel ([x], [y]) of a [uprightW]×[uprightH]
     * image, written to [out] (x, y, z).
     */
    fun deviceDirection(x: Float, y: Float, uprightW: Int, uprightH: Int, longSideFovDeg: Double, out: DoubleArray) {
        val f = focalPx(uprightW, uprightH, longSideFovDeg)
        val dx = (x - uprightW / 2.0) / f
        val dy = -(y - uprightH / 2.0) / f
        val norm = sqrt(dx * dx + dy * dy + 1.0)
        out[0] = dx / norm
        out[1] = dy / norm
        out[2] = -1.0 / norm
    }

    fun focalPx(uprightW: Int, uprightH: Int, longSideFovDeg: Double): Double =
        max(uprightW, uprightH) / 2.0 / tan(Math.toRadians(longSideFovDeg / 2))

    /** Device-frame vector [d] → world (or gyro) frame with device→world rotation [r], into [out]. */
    fun toWorld(r: FloatArray, d: DoubleArray, out: DoubleArray) {
        out[0] = r[0] * d[0] + r[1] * d[1] + r[2] * d[2]
        out[1] = r[3] * d[0] + r[4] * d[1] + r[5] * d[2]
        out[2] = r[6] * d[0] + r[7] * d[1] + r[8] * d[2]
    }
}
