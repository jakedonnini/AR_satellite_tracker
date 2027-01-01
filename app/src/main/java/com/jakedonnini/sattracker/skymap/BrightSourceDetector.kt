package com.jakedonnini.sattracker.skymap

import kotlin.math.max
import kotlin.math.min

/**
 * A bright source found in a camera frame, in buffer pixel coordinates (sub-pixel centroid).
 * [disc] is true for extended sources (the Sun, the Moon), false for point-like ones (stars,
 * planets).
 */
class Blob(val x: Float, val y: Float, val peak: Int, val cells: Int, val disc: Boolean)

/**
 * Finds stars, planets, the Moon and the Sun in a luminance (Y) image (design doc §6.2b).
 *
 * 1. Max-pools the frame into [block]-pixel cells, so a star a few pixels wide still lights up
 *    its cell while the work stays proportional to the cell count.
 * 2. Sets a threshold from the sky background: median + several robust sigmas (MAD), so it
 *    adapts from a black night sky to a bright blue day sky.
 * 3. Grows each local maximum into a connected component at half its height above the
 *    background, so a saturated Sun is one blob, not hundreds.
 * 4. Refines each blob's centroid at full resolution, weighted by brightness above background.
 *
 * Pure Kotlin on a byte array, so it's unit-tested with synthetic images. Not thread-safe:
 * one instance per analysis thread (it reuses its buffers).
 */
class BrightSourceDetector(
    private val block: Int = 8,
    private val maxBlobs: Int = 40,
) {
    private var grid = IntArray(0)
    private var visited = BooleanArray(0)
    private var queue = IntArray(0)
    private var gw = 0
    private var gh = 0
    private val hist = IntArray(256)

    /** Sky background level (median of cell maxima) from the last [detect]. */
    var background = 0
        private set
    var threshold = 0
        private set

    /**
     * @param y luminance bytes; pixel (x, y) is at `y[row * rowStride + x * pixelStride]`.
     */
    fun detect(y: ByteArray, width: Int, height: Int, rowStride: Int, pixelStride: Int = 1): List<Blob> {
        pool(y, width, height, rowStride, pixelStride)
        stats()
        val found = ArrayList<Blob>()
        val n = gw * gh
        if (visited.size < n) visited = BooleanArray(n) else java.util.Arrays.fill(visited, 0, n, false)
        if (queue.size < n) queue = IntArray(n)

        for (cy in BORDER_CELLS until gh - BORDER_CELLS) {
            for (cx in BORDER_CELLS until gw - BORDER_CELLS) {
                val i = cy * gw + cx
                val v = grid[i]
                if (v < threshold || visited[i] || !isLocalMax(cx, cy, v)) continue
                component(i, v, y, width, height, rowStride, pixelStride)?.let(found::add)
            }
        }
        suppressGlare(found, width, height)
        found.sortByDescending { it.peak.toLong() * it.cells }
        return if (found.size > maxBlobs) found.subList(0, maxBlobs) else found
    }

    private fun pool(y: ByteArray, width: Int, height: Int, rowStride: Int, pixelStride: Int) {
        gw = width / block
        gh = height / block
        if (grid.size < gw * gh) grid = IntArray(gw * gh)
        java.util.Arrays.fill(grid, 0, gw * gh, 0)
        for (py in 0 until gh * block) {
            val row = py * rowStride
            val g = (py / block) * gw
            for (cx in 0 until gw) {
                var m = grid[g + cx]
                var o = row + cx * block * pixelStride
                for (k in 0 until block) {
                    val v = y[o].toInt() and 0xFF
                    if (v > m) m = v
                    o += pixelStride
                }
                grid[g + cx] = m
            }
        }
    }

    /** Background = median cell max; noise = 1.4826 × median absolute deviation. */
    private fun stats() {
        val n = gw * gh
        java.util.Arrays.fill(hist, 0)
        for (i in 0 until n) hist[grid[i]]++
        val median = percentile(n / 2)
        java.util.Arrays.fill(hist, 0)
        for (i in 0 until n) hist[min(255, kotlin.math.abs(grid[i] - median))]++
        val sigma = max(MIN_SIGMA, 1.4826 * percentile(n / 2))
        background = median
        threshold = min(MAX_THRESHOLD, max(median + MIN_CONTRAST, (median + K_SIGMA * sigma).toInt()))
    }

    private fun percentile(rank: Int): Int {
        var acc = 0
        for (v in 0..255) {
            acc += hist[v]
            if (acc > rank) return v
        }
        return 255
    }

    /** Ties go to the first cell in scan order, so a flat saturated patch yields one seed. */
    private fun isLocalMax(cx: Int, cy: Int, v: Int): Boolean {
        for (dy in -1..1) for (dx in -1..1) {
            if (dx == 0 && dy == 0) continue
            val o = grid[(cy + dy) * gw + cx + dx]
            if (o > v || (o == v && (dy < 0 || (dy == 0 && dx < 0)))) return false
        }
        return true
    }

    /** Flood-fills cells at ≥ half height, then centroids the full-resolution pixels under them. */
    private fun component(seed: Int, peak: Int, y: ByteArray, width: Int, height: Int, rowStride: Int, pixelStride: Int): Blob? {
        val level = (peak + background) / 2
        var head = 0
        var tail = 0
        queue[tail++] = seed
        visited[seed] = true
        var minX = gw; var maxX = 0; var minY = gh; var maxY = 0
        while (head < tail && tail < MAX_COMPONENT_CELLS) {
            val i = queue[head++]
            val cx = i % gw
            val cy = i / gw
            minX = min(minX, cx); maxX = max(maxX, cx); minY = min(minY, cy); maxY = max(maxY, cy)
            for (dy in -1..1) for (dx in -1..1) {
                val nx = cx + dx
                val ny = cy + dy
                if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                val j = ny * gw + nx
                if (!visited[j] && grid[j] >= level) {
                    visited[j] = true
                    queue[tail++] = j
                }
            }
        }
        val cells = tail
        // Touching the frame edge: the centroid would be biased. Skip it; the next frame will see it whole.
        if (minX < BORDER_CELLS || minY < BORDER_CELLS || maxX >= gw - BORDER_CELLS || maxY >= gh - BORDER_CELLS) return null

        // A disc's halo and bloom are lopsided (lens flare, haze), so centre it on its bright
        // core only; a star is centred on everything above half height.
        val disc = cells >= DISC_MIN_CELLS
        val cut = if (disc) max(level, peak - DISC_CORE_DROP) else level
        var sw = 0.0; var sx = 0.0; var sy = 0.0
        val x0 = minX * block; val x1 = min(width, (maxX + 1) * block)
        val y0 = minY * block; val y1 = min(height, (maxY + 1) * block)
        for (py in y0 until y1) {
            val row = py * rowStride
            for (px in x0 until x1) {
                val v = y[row + px * pixelStride].toInt() and 0xFF
                if (v < cut) continue
                val w = (v - background).toDouble()
                sw += w; sx += w * px; sy += w * py
            }
        }
        if (sw <= 0) return null
        return Blob((sx / sw).toFloat() + 0.5f, (sy / sw).toFloat() + 0.5f, peak, cells, disc)
    }

    /**
     * Removes point detections that are really the Sun's or Moon's glare: anything within its
     * halo, and anything near its lens ghost, which appears mirrored through the image centre.
     * Without this the Moon showed up as itself plus a few "stars" just beside it.
     */
    private fun suppressGlare(found: MutableList<Blob>, width: Int, height: Int) {
        val discs = found.filter { it.disc }
        if (discs.isEmpty()) return
        val size = max(width, height).toFloat()
        found.removeAll { p ->
            !p.disc && discs.any { d ->
                val halo = max(GLARE_MIN_FRACTION * size, GLARE_RADII * kotlin.math.sqrt(d.cells.toFloat()) * block)
                dist2(p.x, p.y, d.x, d.y) < halo * halo ||
                    dist2(p.x, p.y, width - d.x, height - d.y) < (GHOST_FRACTION * size).let { it * it }
            }
        }
    }

    private fun dist2(x0: Float, y0: Float, x1: Float, y1: Float) = (x0 - x1) * (x0 - x1) + (y0 - y1) * (y0 - y1)

    companion object {
        const val BORDER_CELLS = 2
        const val K_SIGMA = 6.0
        const val MIN_SIGMA = 3.0
        /** A source must stand at least this far above the sky to count. */
        const val MIN_CONTRAST = 25
        const val MAX_THRESHOLD = 250
        /** Components this big (in cells) are discs: at 8 px cells the Moon (~24 px) is 9+. */
        const val DISC_MIN_CELLS = 6
        const val MAX_COMPONENT_CELLS = 20_000
        /** A disc is centred on pixels within this much of its peak (its core, not its halo). */
        const val DISC_CORE_DROP = 25
        /** Glare zone around a disc: this many of its own radii, at least this share of the frame (~3°). */
        const val GLARE_RADII = 4f
        const val GLARE_MIN_FRACTION = 0.04f
        /** Lens ghost zone around the disc's mirror image through the frame centre. */
        const val GHOST_FRACTION = 0.03f
    }
}
