package com.secretshopcat

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.util.DisplayMetrics
import android.view.Display
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.nio.ByteBuffer

/** Grabs the screen through MediaProjection and hands the bot the game area as a 1769x995 BGR frame. */
class Capturer(
    private val context: Context,
    private val projection: MediaProjection,
    private val settings: Settings
) {
    private var width = 0
    private var height = 0
    private var dpi = 0
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    @Volatile private var last: Mat? = null

    // game area on screen, in screen pixels (x, y, w, h)
    @Volatile var gameRect = intArrayOf(0, 0, 1, 1)
        private set

    private fun realSize(): IntArray {
        val dm = DisplayMetrics()
        val d = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        d.getRealMetrics(dm)
        return intArrayOf(dm.widthPixels, dm.heightPixels, dm.densityDpi)
    }

    private fun ensureSize() {
        val (w, h, d) = realSize().let { Triple(it[0], it[1], it[2]) }
        if (w == width && h == height && reader != null) return
        width = w
        height = h
        dpi = d
        val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        val vd = display
        if (vd == null) {
            display = projection.createVirtualDisplay(
                "SecretShopCat", w, h, d, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                newReader.surface, null, null,
            )
        } else {
            vd.resize(w, h, d)
            vd.surface = newReader.surface
        }
        reader?.close()
        reader = newReader
        last?.release()
        last = null
    }

    private fun computeGameRect() {
        if (width <= 0 || height <= 0) {
            gameRect = intArrayOf(0, 0, 1, 1)
            return
        }
        if (settings.stretch) {
            gameRect = intArrayOf(0, 0, width, height)
            return
        }
        val target = BASE_W.toDouble() / BASE_H
        if (width.toDouble() / height > target) {
            val gw = (height * target).toInt().coerceAtLeast(1)
            val gx = ((width - gw) / 2).coerceAtLeast(0)
            gameRect = intArrayOf(gx, 0, gw, height)
        } else {
            val gh = (width / target).toInt().coerceAtLeast(1)
            val gy = ((height - gh) / 2).coerceAtLeast(0)
            gameRect = intArrayOf(0, gy, width, gh)
        }
    }

    private fun imageToRgbaMat(image: android.media.Image): Mat {
        val plane = image.planes[0]
        val w = image.width
        val h = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buffer: ByteBuffer = plane.buffer

        if (pixelStride == 4 && rowStride == w * 4) {
            return Mat(h, w, CvType.CV_8UC4, buffer, rowStride.toLong())
        }

        val tight = ByteArray(w * h * 4)
        val rowBytes = ByteArray(rowStride)
        buffer.rewind()
        for (y in 0 until h) {
            val remaining = buffer.remaining()
            if (remaining < rowStride) break
            buffer.get(rowBytes, 0, rowStride)
            if (pixelStride == 4) {
                System.arraycopy(rowBytes, 0, tight, y * w * 4, w * 4)
            } else {
                for (x in 0 until w) {
                    val srcIdx = x * pixelStride
                    val dstIdx = (y * w + x) * 4
                    tight[dstIdx] = rowBytes[srcIdx]
                    tight[dstIdx + 1] = rowBytes[srcIdx + 1]
                    tight[dstIdx + 2] = rowBytes[srcIdx + 2]
                    tight[dstIdx + 3] = rowBytes[srcIdx + 3]
                }
            }
        }
        return Mat(h, w, CvType.CV_8UC4).apply { put(0, 0, tight) }
    }

    /** Newest frame of the game area. Waits up to ~3 s for the first one. */
    @Synchronized
    fun capture(): Mat {
        ensureSize()
        computeGameRect()
        val deadline = System.currentTimeMillis() + 3000
        while (true) {
            val image = reader?.acquireLatestImage()
            if (image != null) {
                var full: Mat? = null
                var cropped: Mat? = null
                var bgr: Mat? = null
                try {
                    full = imageToRgbaMat(image)
                    val g = gameRect
                    val x = g[0].coerceIn(0, (full.cols() - 1).coerceAtLeast(0))
                    val y = g[1].coerceIn(0, (full.rows() - 1).coerceAtLeast(0))
                    val cw = g[2].coerceAtLeast(1).coerceAtMost((full.cols() - x).coerceAtLeast(1))
                    val ch = g[3].coerceAtLeast(1).coerceAtMost((full.rows() - y).coerceAtLeast(1))
                    cropped = Mat(full, Rect(x, y, cw, ch))

                    bgr = Mat()
                    Imgproc.cvtColor(cropped, bgr, Imgproc.COLOR_RGBA2BGR)

                    val out = Mat()
                    val interp = if (bgr.cols() > BASE_W) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR
                    Imgproc.resize(bgr, out, Size(BASE_W.toDouble(), BASE_H.toDouble()), 0.0, 0.0, interp)

                    val prev = last
                    last = out
                    if (prev != null && prev !== out) {
                        try { prev.release() } catch (_: Exception) {}
                    }
                } finally {
                    try { bgr?.release() } catch (_: Exception) {}
                    try { cropped?.release() } catch (_: Exception) {}
                    try { full?.release() } catch (_: Exception) {}
                    image.close()
                }
                last?.let { return it.clone() }
            }
            last?.let { return it.clone() }
            if (System.currentTimeMillis() > deadline) {
                throw Stop("Screen capture gave no image. Reopen the app and allow screen capture again.")
            }
            Thread.sleep(20)
        }
    }

    /** Game-frame point -> screen pixel. */
    fun toScreen(x: Int, y: Int): IntArray {
        val g = gameRect
        return intArrayOf(
            g[0] + Math.round(x.toDouble() * g[2] / BASE_W).toInt(),
            g[1] + Math.round(y.toDouble() * g[3] / BASE_H).toInt()
        )
    }

    fun isPortrait() = realSize().let { it[1] > it[0] }

    fun release() {
        try { display?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection.stop() } catch (_: Exception) {}
        try { last?.release() } catch (_: Exception) {}
        last = null
        display = null
        reader = null
    }
}