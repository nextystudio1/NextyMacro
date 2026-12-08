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

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var running = false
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 260
        }

        setupDrag(bubbleView, params)
        windowManager.addView(bubbleView, params)

        btnPlay.setOnClickListener {
            running = !running
            if (running) {
                btnPlay.text = "■ STOP"
                txtInfo.text = "Running macro..."
                handler.post(macroLoop)
            } else {
                btnPlay.text = "▶ RUN"
                txtInfo.text = "Stopped"
                handler.removeCallbacks(macroLoop)
            }
        }

        bubbleView.findViewById<Button>(R.id.btnBubblePick).setOnClickListener {
            val bmp = captureBitmap()
            if (bmp != null) {
                val cx = bmp.width / 2
                val cy = bmp.height / 2
                val px = bmp.getPixel(cx, cy)
                txtInfo.text = "Center ($cx,$cy) RGB=[${Color.red(px)},${Color.green(px)},${Color.blue(px)}]"
                bmp.recycle()
            } else {
                txtInfo.text = "Belum ada izin Screen Capture"
            }
        }

        bubbleView.findViewById<Button>(R.id.btnBubbleClose).setOnClickListener {
            stopSelf()
        }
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
            txtInfo.text = "Screen Checker Siap"
        }
        return START_STICKY
    }

    private val macroLoop = object : Runnable {
        override fun run() {
            if (!running) return
            val acc = MacroAccessibilityService.instance
            if (acc == null) {
                txtInfo.text = "Accessibility belum aktif!"
                handler.postDelayed(this, 1000L)
                return
            }

            val prefs = getSharedPreferences("nexty_macro", Context.MODE_PRIVATE)
            val raw = prefs.getString("blocks_json", "[]") ?: "[]"
            val bmp = captureBitmap()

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
                        "pixel" -> {
                            if (bmp != null && cond != null) {
                                val x = cond.optInt("x", 0).coerceIn(0, bmp.width - 1)
                                val y = cond.optInt("y", 0).coerceIn(0, bmp.height - 1)
                                val rgb = cond.optJSONArray("rgb")
                                val tol = cond.optInt("tol", 25)
                                if (rgb != null && rgb.length() >= 3) {
                                    val px = bmp.getPixel(x, y)
                                    abs(Color.red(px) - rgb.getInt(0)) <= tol &&
                                        abs(Color.green(px) - rgb.getInt(1)) <= tol &&
                                        abs(Color.blue(px) - rgb.getInt(2)) <= tol
                                } else false
                            } else false
                        }
                        else -> false
                    }

                    if (ok) {
                        matched = true
                        val name = blk.optString("name", "Block ${i + 1}")
                        txtInfo.text = "MATCH: $name"
                        val acts = blk.optJSONArray("actions")
                        if (acts != null) {
                            for (a in 0 until acts.length()) {
                                val act = acts.getJSONObject(a)
                                when (act.optString("type")) {
                                    "tap" -> acc.performTap(act.optDouble("x").toFloat(), act.optDouble("y").toFloat())
                                    "hold" -> acc.performTap(
                                        act.optDouble("x").toFloat(),
                                        act.optDouble("y").toFloat(),
                                        act.optLong("ms", 700L)
                                    )
                                    "swipe" -> acc.performSwipe(
                                        act.optDouble("x1").toFloat(),
                                        act.optDouble("y1").toFloat(),
                                        act.optDouble("x2").toFloat(),
                                        act.optDouble("y2").toFloat(),
                                        act.optLong("ms", 300L)
                                    )
                                }
                            }
                        }
                        break
                    }
                }
                if (!matched) {
                    txtInfo.text = "Scanning layar..."
                }
            } catch (e: Exception) {
                txtInfo.text = "JSON Error: ${e.message}"
            } finally {
                bmp?.recycle()
            }

            handler.postDelayed(this, 350L)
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
                .setContentTitle("NextyMacro Aktif")
                .setContentText("Floating macro & screen checker berjalan")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("NextyMacro Aktif")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }
        startForeground(101, notif)
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(macroLoop)
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        if (::bubbleView.isInitialized) {
            windowManager.removeView(bubbleView)
        }
        super.onDestroy()
    }
}
