package com.nextystudio.macro

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import org.json.JSONArray
import kotlin.math.abs

class FloatingMacroService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: View
    private lateinit var txtInfo: TextView
    private lateinit var btnPlay: Button

    private var crosshairView: View? = null
    private var crosshairParams: WindowManager.LayoutParams? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var running = false
    private var hitCount = 0
    private val handler = Handler(Looper.getMainLooper())
    private var screenW = 1080
    private var screenH = 1920
    private var screenDpi = 320

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotif()

        val metrics = resources.displayMetrics
        screenW = metrics.widthPixels
        screenH = metrics.heightPixels
        screenDpi = metrics.densityDpi

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        bubbleView = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        txtInfo = bubbleView.findViewById(R.id.txtBubbleInfo)
        btnPlay = bubbleView.findViewById(R.id.btnBubblePlay)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 36
            y = 240
        }

        setupDrag(bubbleView, params)
        windowManager.addView(bubbleView, params)

        btnPlay.setOnClickListener {
            running = !running
            if (running) {
                hitCount = 0
                btnPlay.text = "■ STOP"
                txtInfo.text = "RUNNING..."
                handler.post(macroLoop)
            } else {
                btnPlay.text = "▶ RUN"
                txtInfo.text = "STOPPED (Total: $hitCount)"
                handler.removeCallbacks(macroLoop)
            }
        }

        bubbleView.findViewById<Button>(R.id.btnBubblePick).setOnClickListener {
            showCrosshair()
        }

        bubbleView.findViewById<Button>(R.id.btnBubbleClose).setOnClickListener {
            stopSelf()
        }
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun showCrosshair() {
        removeCrosshair()
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_crosshair, null)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW / 2 - 60
            y = screenH / 2 - 60
        }
        setupDrag(view, p)

        view.findViewById<Button>(R.id.btnLockPoint).setOnClickListener {
            val pxX = (p.x + view.width / 2).coerceIn(0, screenW - 1)
            val pxY = (p.y + view.height / 2).coerceIn(0, screenH - 1)
            var r = 220; var g = 70; var b = 70
            val bmp = captureBitmap()
            if (bmp != null) {
                val color = bmp.getPixel(pxX.coerceIn(0, bmp.width - 1), pxY.coerceIn(0, bmp.height - 1))
                r = Color.red(color)
                g = Color.green(color)
                b = Color.blue(color)
                bmp.recycle()
            }
            getSharedPreferences("nexty_macro", Context.MODE_PRIVATE).edit()
                .putInt("picked_x", pxX)
                .putInt("picked_y", pxY)
                .putString("picked_rgb", "$r,$g,$b")
                .apply()
            txtInfo.text = "Locked ($pxX,$pxY) RGB=$r,$g,$b"
            removeCrosshair()
        }

        view.findViewById<Button>(R.id.btnCancelPick).setOnClickListener {
            removeCrosshair()
        }

        crosshairView = view
        crosshairParams = p
        windowManager.addView(view, p)
        txtInfo.text = "Geser ✚ ke target lalu LOCK"
    }

    private fun removeCrosshair() {
        crosshairView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        crosshairView = null
        crosshairParams = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("data", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("data")
        }

        if (code == Activity.RESULT_OK && data != null && mediaProjection == null) {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mgr.getMediaProjection(code, data)
            imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "NextyMacroCap",
                screenW, screenH, screenDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, null
            )
            txtInfo.text = "Siap | Tekan RUN atau PICK"
        }
        return START_STICKY
    }

    private val macroLoop = object : Runnable {
        override fun run() {
            if (!running) return
            val acc = MacroAccessibilityService.instance
            if (acc == null) {
                txtInfo.text = "Aktifkan Accessibility dulu!"
                handler.postDelayed(this, 1000L)
                return
            }

            val prefs = getSharedPreferences("nexty_macro", Context.MODE_PRIVATE)
            val raw = prefs.getString("blocks_json", "[]") ?: "[]"
            val bmp = captureBitmap()
            var nextDelay = 450L

            try {
                val arr = JSONArray(raw)
                var matched = false
                for (i in 0 until arr.length()) {
                    val blk = arr.getJSONObject(i)
                    if (!blk.optBoolean("enabled", true)) continue

                    val cond = blk.optJSONObject("condition")
                    val cType = cond?.optString("type", "always") ?: "always"
                    val ok = when (cType) {
                        "always" -> true
                        "pixel", "not_pixel" -> {
                            if (bmp != null && cond != null) {
                                val x = cond.optInt("x", 0).coerceIn(0, bmp.width - 1)
                                val y = cond.optInt("y", 0).coerceIn(0, bmp.height - 1)
                                val rgb = cond.optJSONArray("rgb")
                                val tol = cond.optInt("tol", 25)
                                if (rgb != null && rgb.length() >= 3) {
                                    val px = bmp.getPixel(x, y)
                                    val same = abs(Color.red(px) - rgb.getInt(0)) <= tol &&
                                        abs(Color.green(px) - rgb.getInt(1)) <= tol &&
                                        abs(Color.blue(px) - rgb.getInt(2)) <= tol
                                    if (cType == "pixel") same else !same
                                } else false
                            } else false
                        }
                        else -> true
                    }

                    if (ok) {
                        matched = true
                        hitCount++
                        val name = blk.optString("name", "Blok ${i + 1}")
                        val acts = blk.optJSONArray("actions")
                        if (acts != null) {
                            for (a in 0 until acts.length()) {
                                val act = acts.getJSONObject(a)
                                when (act.optString("type")) {
                                    "tap" -> acc.performTap(
                                        act.optDouble("x", 540.0).toFloat(),
                                        act.optDouble("y", 1200.0).toFloat(),
                                        act.optLong("ms", 60L)
                                    )
                                    "hold" -> acc.performTap(
                                        act.optDouble("x", 540.0).toFloat(),
                                        act.optDouble("y", 1200.0).toFloat(),
                                        act.optLong("ms", 700L)
                                    )
                                    "swipe" -> acc.performSwipe(
                                        act.optDouble("x1", 540.0).toFloat(),
                                        act.optDouble("y1", 1400.0).toFloat(),
                                        act.optDouble("x2", 540.0).toFloat(),
                                        act.optDouble("y2", 900.0).toFloat(),
                                        act.optLong("ms", 300L)
                                    )
                                    "sleep" -> nextDelay = act.optLong("ms", 450L)
                                }
                            }
                        }
                        txtInfo.text = "RUN #$hitCount: $name"
                        break
                    }
                }
                if (!matched) {
                    txtInfo.text = "Scan (#$hitCount): menunggu kondisi"
                }
            } catch (e: Exception) {
                txtInfo.text = "Err: ${e.message}"
            } finally {
                bmp?.recycle()
            }

            handler.postDelayed(this, nextDelay.coerceIn(100L, 10000L))
        }
    }

    private fun captureBitmap(): Bitmap? {
        val img = imageReader?.acquireLatestImage() ?: return null
        return try {
            val plane = img.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenW
            val bmp = Bitmap.createBitmap(screenW + rowPadding / pixelStride, screenH, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(buffer)
            Bitmap.createBitmap(bmp, 0, 0, screenW, screenH)
        } catch (_: Exception) {
            null
        } finally {
            img.close()
        }
    }

    private fun setupDrag(view: View, params: WindowManager.LayoutParams) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(view, params)
                    true
                }
                else -> false
            }
        }
    }

    private fun startForegroundNotif() {
        val chId = "nexty_macro_ch"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(chId, "NextyMacro Overlay", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, chId)
                .setContentTitle("NextyMacro FINAL")
                .setContentText("Floating macro & target picker aktif")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("NextyMacro FINAL")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }
        startForeground(101, notif)
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(macroLoop)
        removeCrosshair()
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        if (::bubbleView.isInitialized) {
            windowManager.removeView(bubbleView)
        }
        super.onDestroy()
    }
}
