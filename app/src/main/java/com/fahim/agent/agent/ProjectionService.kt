package com.fahim.agent.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.Image
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream

/**
 * Screen vision: mirrors the display into an ImageReader, keeps the newest
 * frame as a downscaled JPEG (base64, for Gemini) plus a small preview
 * bitmap, and broadcasts a frame event for the console preview.
 */
class ProjectionService : Service() {

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("stop", false) == true) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null) return START_STICKY
        val code = intent?.getIntExtra("code", -1) ?: -1
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (code < 0 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground()

        worker = HandlerThread("fahim-vision").also { it.start() }
        handler = Handler(worker!!.looper)
        try {
            val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = mgr.getMediaProjection(code, data)
        } catch (t: Throwable) {
            stopSelf()
            return START_NOT_STICKY
        }
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                cleanup()
                stopSelf()
            }
        }, handler)

        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ r ->
            val image = try {
                r.acquireLatestImage()
            } catch (_: Throwable) {
                null
            }
            if (image != null) {
                consume(image)
            }
        }, handler)
        display = projection?.createVirtualDisplay(
            "fahim_agent_vision", w, h, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, handler
        )
        active = true
        return START_STICKY
    }

    private fun consume(image: Image) {
        try {
            val bmp = toBitmap(image) ?: return
            val jpeg = toJpegB64(bmp)
            latestJpegB64 = jpeg
            latestPreview = scaleTo(bmp, 420)
            latestAt = System.currentTimeMillis()
            try {
                sendBroadcast(Intent(ACTION_FRAME).setPackage(packageName))
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
        } finally {
            try {
                image.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun toBitmap(image: Image): Bitmap? {
        val plane = image.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val w = image.width
        val h = image.height
        val pixels = IntArray(w * h)
        if (pixelStride == 4 && rowStride == w * 4) {
            buf.rewind()
            buf.asIntBuffer().get(pixels)
        } else {
            var off = 0
            for (y in 0 until h) {
                off = y * rowStride
                for (x in 0 until w) {
                    val p = off + x * pixelStride
                    val r = buf.get(p).toInt() and 0xFF
                    val g = buf.get(p + 1).toInt() and 0xFF
                    val b = buf.get(p + 2).toInt() and 0xFF
                    pixels[y * w + x] = (-0x1000000) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        return try {
            Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            null
        }
    }

    private fun toJpegB64(bmp: Bitmap): String? {
        return try {
            val scaled = scaleTo(bmp, 720)
            val bos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 55, bos)
            Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        }
    }

    private fun scaleTo(src: Bitmap, maxDim: Int): Bitmap {
        val max = maxOf(src.width, src.height)
        if (max <= maxDim) return src
        val f = maxDim.toFloat() / max
        return Bitmap.createScaledBitmap(
            src, (src.width * f).toInt().coerceAtLeast(1),
            (src.height * f).toInt().coerceAtLeast(1), true
        )
    }

    private fun goForeground() {
        val channel = NotificationChannel(
            CHANNEL_ID, "Screen vision", NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Fahim Agent")
            .setContentText("Screen vision is on — the AI can see your screen")
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Throwable) {
        }
    }

    private fun cleanup() {
        try {
            display?.release()
        } catch (_: Throwable) {
        }
        display = null
        try {
            reader?.close()
        } catch (_: Throwable) {
        }
        reader = null
        try {
            projection?.stop()
        } catch (_: Throwable) {
        }
        projection = null
        worker?.quitSafely()
        worker = null
        active = false
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    companion object {
        const val ACTION_FRAME = "com.fahim.agent.FRAME"
        private const val CHANNEL_ID = "agent_vision"
        private const val NOTIF_ID = 3002

        @Volatile var active: Boolean = false
        @Volatile var latestJpegB64: String? = null
        @Volatile var latestPreview: Bitmap? = null
        @Volatile var latestAt: Long = 0L

        fun requestStop(context: Context) {
            context.startService(Intent(context, ProjectionService::class.java).putExtra("stop", true))
        }
    }
}
