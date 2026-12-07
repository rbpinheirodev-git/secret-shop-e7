package com.secretshopcat

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

class AndroidGameIO(
    private val service: AccessibilityService,
    private val imageReaderProvider: () -> ImageReader?,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val isCancelled: () -> Boolean = { false },
) : GameIO {

    companion object {
        const val GAME_WIDTH = 1769.0
        const val GAME_HEIGHT = 995.0
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastFrameRef = AtomicReference<Mat?>(null)

    private fun scaleX(gameX: Int): Float =
        ((gameX.coerceIn(0, GAME_WIDTH.toInt())) / GAME_WIDTH * screenWidth).toFloat()

    private fun scaleY(gameY: Int): Float =
        ((gameY.coerceIn(0, GAME_HEIGHT.toInt())) / GAME_HEIGHT * screenHeight).toFloat()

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

        // Fallback para o último frame válido caso nenhum novo frame esteja pronto no instante exato
        return lastFrameRef.get()?.clone() ?: Mat()
    }

    override fun click(x: Int, y: Int) {
        if (isCancelled()) return
        val px = scaleX(x)
        val py = scaleY(y)

        val path = Path().apply {
            moveTo(px, py)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        dispatchGestureBlocking(stroke)
    }

    override fun drag(x: Int, y1: Int, y2: Int, slowness: Int) {
        if (isCancelled()) return
        val px = scaleX(x)
        val startY = scaleY(y1)
        val endY = scaleY(y2)

        val durationMs = (220L + slowness.coerceAtLeast(0) * 90L).coerceAtMost(800L)
        val path = Path().apply {
            moveTo(px, startY)
            lineTo(px, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        dispatchGestureBlocking(stroke)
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

    private fun dispatchGestureBlocking(stroke: GestureDescription.StrokeDescription) {
        val latch = CountDownLatch(1)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        mainHandler.post {
            val ok = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        latch.countDown()
                    }
                },
                null
            )
            if (!ok) {
                latch.countDown()
            }
        }

        latch.await(1500, TimeUnit.MILLISECONDS)
    }

    fun release() {
        lastFrameRef.getAndSet(null)?.release()
    }
}