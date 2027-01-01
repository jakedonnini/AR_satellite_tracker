package com.jakedonnini.sattracker.sensors

import kotlin.math.sqrt

/**
 * The last ~1.3 s of gyro (game rotation vector) attitude as timestamped unit quaternions, so
 * the attitude at any recent moment can be looked up (design doc §6.2b):
 * - a camera frame is matched to the attitude when it was captured, not when it arrived;
 * - the overlay is drawn with the attitude of the preview frame on screen, so it moves with the
 *   camera image instead of ahead of or behind it.
 *
 * Quaternions are (w, x, y, z) as in TYPE_GAME_ROTATION_VECTOR; [toMatrix] matches Android's
 * SensorManager.getRotationMatrixFromVector. Written by the sensor thread, read by the UI and
 * camera threads, so access is synchronized. Pure Kotlin for tests.
 */
class RotationHistory(private val capacity: Int = 256) {
    private val t = LongArray(capacity)
    private val q = DoubleArray(capacity * 4)
    private var head = 0 // next write slot
    private var size = 0

    @Synchronized
    fun add(timestampNanos: Long, w: Double, x: Double, y: Double, z: Double) {
        val n = sqrt(w * w + x * x + y * y + z * z)
        t[head] = timestampNanos
        q[head * 4] = w / n; q[head * 4 + 1] = x / n; q[head * 4 + 2] = y / n; q[head * 4 + 3] = z / n
        head = (head + 1) % capacity
        if (size < capacity) size++
    }

    @Synchronized
    fun clear() {
        size = 0
        head = 0
    }

    /** Timestamp of the newest sample, or null when empty. */
    @Synchronized
    fun newestNanos(): Long? = if (size == 0) null else t[(head - 1 + capacity) % capacity]

    /**
     * Attitude at [timestampNanos] as a device→world rotation matrix in [out], interpolated
     * (normalized lerp, fine across 5–20 ms sample gaps) between the neighbouring samples.
     * Times after the newest sample use the newest. Returns false if the time is older than
     * everything kept, or nothing is kept yet.
     */
    @Synchronized
    fun matrixAt(timestampNanos: Long, out: FloatArray): Boolean {
        if (size == 0) return false
        val newest = (head - 1 + capacity) % capacity
        if (timestampNanos >= t[newest]) {
            toMatrix(q[newest * 4], q[newest * 4 + 1], q[newest * 4 + 2], q[newest * 4 + 3], out)
            return true
        }
        // Walk back to the sample at or before the time.
        var i = newest
        for (k in 1 until size) {
            val prev = (i - 1 + capacity) % capacity
            if (t[prev] <= timestampNanos) {
                val f = (timestampNanos - t[prev]).toDouble() / (t[i] - t[prev]).coerceAtLeast(1)
                // Same hemisphere so the blend takes the short way round.
                val s = if (dot(prev, i) < 0) -1.0 else 1.0
                var w = q[prev * 4] + (s * q[i * 4] - q[prev * 4]) * f
                var x = q[prev * 4 + 1] + (s * q[i * 4 + 1] - q[prev * 4 + 1]) * f
                var y = q[prev * 4 + 2] + (s * q[i * 4 + 2] - q[prev * 4 + 2]) * f
                var z = q[prev * 4 + 3] + (s * q[i * 4 + 3] - q[prev * 4 + 3]) * f
                val n = sqrt(w * w + x * x + y * y + z * z)
                w /= n; x /= n; y /= n; z /= n
                toMatrix(w, x, y, z, out)
                return true
            }
            i = prev
        }
        return false
    }

    private fun dot(a: Int, b: Int) =
        q[a * 4] * q[b * 4] + q[a * 4 + 1] * q[b * 4 + 1] + q[a * 4 + 2] * q[b * 4 + 2] + q[a * 4 + 3] * q[b * 4 + 3]

    companion object {
        /** Same formula as SensorManager.getRotationMatrixFromVector (row-major 3x3). */
        fun toMatrix(w: Double, x: Double, y: Double, z: Double, out: FloatArray) {
            out[0] = (1 - 2 * y * y - 2 * z * z).toFloat()
            out[1] = (2 * x * y - 2 * z * w).toFloat()
            out[2] = (2 * x * z + 2 * y * w).toFloat()
            out[3] = (2 * x * y + 2 * z * w).toFloat()
            out[4] = (1 - 2 * x * x - 2 * z * z).toFloat()
            out[5] = (2 * y * z - 2 * x * w).toFloat()
            out[6] = (2 * x * z - 2 * y * w).toFloat()
            out[7] = (2 * y * z + 2 * x * w).toFloat()
            out[8] = (1 - 2 * x * x - 2 * y * y).toFloat()
        }

        /** w from a rotation-vector event's x, y, z when the sensor doesn't send it. */
        fun wFrom(x: Double, y: Double, z: Double): Double = sqrt((1 - x * x - y * y - z * z).coerceAtLeast(0.0))
    }
}
