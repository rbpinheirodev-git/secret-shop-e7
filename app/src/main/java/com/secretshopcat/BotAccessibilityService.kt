package com.secretshopcat

import android.graphics.Bitmap
import android.media.ImageReader
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

class AndroidGameIO(
    private val imageReaderProvider: () -> ImageReader?,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val isCancelled: () -> Boolean = { false },
    private val onGestureFailed: ((String) -> Unit)? = null,
) : GameIO {

    companion object {
        const val GAME_WIDTH = 1769.0
        const val GAME_HEIGHT = 995.0
    }

    private val lastFrameRef = AtomicReference<Mat?>(null)

    private fun scaleX(gameX: Int): Int =
        ((gameX.coerceIn(0, GAME_WIDTH.toInt())) / GAME_WIDTH * screenWidth)
            .roundToInt()
            .coerceIn(0, (screenWidth - 1).coerceAtLeast(0))

    private fun scaleY(gameY: Int): Int =
        ((gameY.coerceIn(0, GAME_HEIGHT.toInt())) / GAME_HEIGHT * screenHeight)
            .roundToInt()
            .coerceIn(0, (screenHeight - 1).coerceAtLeast(0))

    override fun capture(): Mat {
        val reader = imageReaderProvider()
        val image = reader?.acquireLatestImage()

        if (image != null) {
            try {
                val plane = image.planes[0]
                val width = image.width
                val height = image.height
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val rowPadding = rowStride - pixelStride * width

                val rawBitmap = Bitmap.createBitmap(
                    width + rowPadding / pixelStride,
                    height,
                    Bitmap.Config.ARGB_8888
                )
                rawBitmap.copyPixelsFromBuffer(plane.buffer)

                val cropped = if (rawBitmap.width != width || rawBitmap.height != height) {
                    Bitmap.createBitmap(rawBitmap, 0, 0, width, height)
                } else {
                    rawBitmap
                }

                val rgba = Mat()
                Utils.bitmapToMat(cropped, rgba)

                val bgr = Mat()
                Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
                rgba.release()

                val normalized = if (bgr.cols() != GAME_WIDTH.toInt() || bgr.rows() != GAME_HEIGHT.toInt()) {
                    Mat().also { dst ->
                        Imgproc.resize(bgr, dst, Size(GAME_WIDTH, GAME_HEIGHT))
                        bgr.release()
                    }
                } else {
                    bgr
                }

                if (cropped !== rawBitmap) cropped.recycle()
                rawBitmap.recycle()

                lastFrameRef.getAndSet(normalized)?.release()
                return normalized.clone()
            } finally {
                image.close()
            }
        }

        return lastFrameRef.get()?.clone() ?: Mat()
    }

    override fun click(x: Int, y: Int) {
        if (isCancelled()) return
        val service = BotAccessibilityService.instance
        if (service == null) {
            onGestureFailed?.invoke("AccessibilityService not connected.")
            return
        }
        val ok = service.tap(scaleX(x), scaleY(y))
        if (!ok) {
            onGestureFailed?.invoke("Tap failed at ($x, $y).")
        }
    }

    override fun drag(x: Int, y1: Int, y2: Int, slowness: Int) {
        if (isCancelled()) return
        val service = BotAccessibilityService.instance
        if (service == null) {
            onGestureFailed?.invoke("AccessibilityService not connected.")
            return
        }
        val durationMs = (240L + slowness.coerceAtLeast(0) * 100L).coerceAtMost(850L)
        val ok = service.drag(scaleX(x), scaleY(y1), scaleY(y2), durationMs)
        if (!ok) {
            onGestureFailed?.invoke("Drag failed at x=$x ($y1 -> $y2).")
        }
    }

    override fun wait(seconds: Double) {
        if (seconds <= 0.0 || isCancelled()) return
        val totalMs = (seconds * 1000.0).toLong()
        var elapsed = 0L
        val step = 25L
        while (elapsed < totalMs && !isCancelled()) {
            val sleepNow = minOf(step, totalMs - elapsed)
            try {
                Thread.sleep(sleepNow)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
            elapsed += sleepNow
        }
    }

    fun release() {
        lastFrameRef.getAndSet(null)?.release()
    }
}