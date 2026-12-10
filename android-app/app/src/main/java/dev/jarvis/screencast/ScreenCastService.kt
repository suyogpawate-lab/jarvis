package dev.jarvis.screencast

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import java.io.ByteArrayOutputStream

class ScreenCastService : Service() {
    companion object {
        const val ACTION_START = "dev.jarvis.screencast.START"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL = "jarvis_screen_cast"
        private const val TAG = "JARVIS-SCREEN-CAST"
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    @Volatile private var lastSent = 0L
    @Volatile private var capturedFrames = 0L
    @Volatile private var failedFrames = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) return START_NOT_STICKY
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        if (data == null || code == 0) {
            Log.e(TAG, "MediaProjection permission result was empty.")
            stopSelf()
            return START_NOT_STICKY
        }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "JARVIS screen cast", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        val notification = nb.setContentTitle("JARVIS screen cast active")
            .setContentText("Screen frames are processed locally on this device")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(21340, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(21340, notification)
        }

        try {
            beginCapture(code, data)
        } catch (error: Exception) {
            Log.e(TAG, "Could not start MediaProjection capture.", error)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun beginCapture(code: Int, data: Intent) {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        require(metrics.widthPixels > 0 && metrics.heightPixels > 0) { "Android returned invalid display dimensions." }

        val scale = minOf(1f, 960f / metrics.widthPixels.toFloat())
        val width = (metrics.widthPixels * scale).toInt().coerceAtLeast(1)
        val height = (metrics.heightPixels * scale).toInt().coerceAtLeast(1)

        thread = HandlerThread("jarvis-screen-capture").also { it.start() }
        val handler = Handler(thread!!.looper)
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(code, data)
            ?: error("Android did not create a MediaProjection instance.")

        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "Android stopped screen sharing.")
                stopSelf()
            }
        }, handler)

        reader?.setOnImageAvailableListener({ source ->
            val now = System.currentTimeMillis()
            if (now - lastSent < 160) {
                source.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes.firstOrNull() ?: error("ImageReader returned no pixel plane.")
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                require(pixelStride >= 4 && rowStride >= image.width * pixelStride) {
                    "Unsupported screen pixel layout (pixelStride=$pixelStride, rowStride=$rowStride)."
                }

                val sourceBuffer = plane.buffer.duplicate()
                val pixels = IntArray(image.width * image.height)
                for (row in 0 until image.height) {
                    val rowStart = row * rowStride
                    for (column in 0 until image.width) {
                        val offset = rowStart + column * pixelStride
                        val red = sourceBuffer.get(offset).toInt() and 0xff
                        val green = sourceBuffer.get(offset + 1).toInt() and 0xff
                        val blue = sourceBuffer.get(offset + 2).toInt() and 0xff
                        val alpha = sourceBuffer.get(offset + 3).toInt() and 0xff
                        pixels[row * image.width + column] =
                            (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                    }
                }

                val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.setPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                    val jpeg = ByteArrayOutputStream().use { bytes ->
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 65, bytes)) {
                            "Android could not encode the screen frame as JPEG."
                        }
                        bytes.toByteArray()
                    }
                    if (jpeg.isNotEmpty()) {
                        ScreenFrameBus.publish(jpeg)
                        capturedFrames++
                        lastSent = now
                    }
                } finally {
                    bitmap.recycle()
                }
            } catch (error: Exception) {
                failedFrames++
                if (failedFrames <= 3 || failedFrames % 50L == 0L) {
                    Log.w(TAG, "Frame capture failed ($failedFrames failures, $capturedFrames frames): ${error.message}", error)
                }
            } finally {
                image.close()
            }
        }, handler)

        display = projection?.createVirtualDisplay(
            "JARVIS Live Screen",
            width,
            height,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader?.surface,
            null,
            handler
        ) ?: error("Android did not create the screen VirtualDisplay.")
        Log.i(TAG, "Live screen capture active at ${width}x${height}. Frames are RAM-only.")
    }

    override fun onDestroy() {
        try { display?.release() } catch (_: Exception) {}
        display = null
        try { reader?.close() } catch (_: Exception) {}
        reader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        ScreenFrameBus.clear()
        thread?.quitSafely()
        thread = null
        Log.i(TAG, "Screen cast stopped. Captured=$capturedFrames failed=$failedFrames.")
        stopForeground(true)
        super.onDestroy()
    }
}
