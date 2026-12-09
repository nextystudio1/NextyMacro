package com.nextystudio.macro

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

class FloatingMacroService : Service() {

    private data class DraftItem(val file: File, var bitmap: Bitmap)

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: View
    private lateinit var txtInfo: TextView
    private lateinit var txtDraftSlot: TextView
    private lateinit var btnRun: Button

    private var markerView: View? = null
    private var markerParams: WindowManager.LayoutParams? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var isRunning = false
    private var replaceMode = false
    private var clickCount = 0
    private var selectedIndex = 0
    private val drafts = mutableListOf<DraftItem>()
    private val handler = Handler(Looper.getMainLooper())

    private var screenW = 1080
    private var screenH = 1920
    private var screenDpi = 320

    private val draftsDir: File
        get() = File(filesDir, "drafts").apply { if (!exists()) mkdirs() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotif()

        val dm = resources.displayMetrics
        screenW = dm.widthPixels.coerceAtLeast(360)
        screenH = dm.heightPixels.coerceAtLeast(640)
        screenDpi = dm.densityDpi.coerceAtLeast(160)

        loadDraftsFromDisk()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        bubbleView = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        txtInfo = bubbleView.findViewById(R.id.txtInfo)
        txtDraftSlot = bubbleView.findViewById(R.id.txtDraftSlot)
        btnRun = bubbleView.findViewById(R.id.btnRunImg)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 16
            y = 200
        }

        setupDrag(bubbleView, params)
        windowManager.addView(bubbleView, params)
        updateSlotLabel()

        bubbleView.findViewById<Button>(R.id.btnPrevDraft).setOnClickListener {
            if (drafts.isEmpty()) return@setOnClickListener
            selectedIndex = if (selectedIndex - 1 < 0) drafts.size - 1 else selectedIndex - 1
            updateSlotLabel()
            txtInfo.text = "Pilih Draft #${selectedIndex + 1}"
        }

        bubbleView.findViewById<Button>(R.id.btnNextDraft).setOnClickListener {
            if (drafts.isEmpty()) return@setOnClickListener
            selectedIndex = (selectedIndex + 1) % drafts.size
            updateSlotLabel()
            txtInfo.text = "Pilih Draft #${selectedIndex + 1}"
        }

        bubbleView.findViewById<Button>(R.id.btnSnapImg).setOnClickListener {
            if (isRunning) stopSearchLoop()
            replaceMode = false
            showMarker()
            txtInfo.text = "Geser [ ✚ ] ke gambar lalu tekan AMBIL IMG"
        }

        bubbleView.findViewById<Button>(R.id.btnReplaceDraft).setOnClickListener {
            if (isRunning) stopSearchLoop()
            if (drafts.isEmpty() || selectedIndex !in drafts.indices) {
                txtInfo.text = "Belum ada draft untuk diganti"
                return@setOnClickListener
            }
            replaceMode = true
            showMarker()
            txtInfo.text = "Ganti Draft #${selectedIndex + 1}: geser [ ✚ ] lalu AMBIL IMG"
        }

        bubbleView.findViewById<Button>(R.id.btnDelDraft).setOnClickListener {
            if (isRunning) stopSearchLoop()
            removeMarker()
            if (drafts.isEmpty() || selectedIndex !in drafts.indices) {
                txtInfo.text = "Tidak ada draft untuk dihapus"
                return@setOnClickListener
            }
            val removedNum = selectedIndex + 1
            val item = drafts.removeAt(selectedIndex)
            item.bitmap.recycle()
            if (item.file.exists()) item.file.delete()

            if (drafts.isEmpty()) {
                selectedIndex = 0
            } else if (selectedIndex >= drafts.size) {
                selectedIndex = drafts.size - 1
            }
            updateSlotLabel()
            txtInfo.text = "Draft #$removedNum dihapus"
        }

        btnRun.setOnClickListener {
            if (isRunning) {
                stopSearchLoop()
                return@setOnClickListener
            }
            if (drafts.isEmpty()) {
                txtInfo.text = "Draft masih 0! Tekan + SNAP -> AMBIL IMG dulu"
                return@setOnClickListener
            }
            if (MacroAccessibilityService.instance == null) {
                txtInfo.text = "Accessibility OFF! Buka app -> tombol 2 -> aktifkan NextyMacro"
                return@setOnClickListener
            }
            removeMarker()
            isRunning = true
            clickCount = 0
            btnRun.text = "■ STOP"
            val capState = if (mediaProjection != null) "ScreenCap OK" else "No ScreenCap"
            txtInfo.text = "RUN aktif (${drafts.size} draft | $capState)"
            handler.post(searchAndClickLoop)
        }

        bubbleView.findViewById<Button>(R.id.btnCloseAll).setOnClickListener {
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
            try {
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val mp = mgr.getMediaProjection(code, data)
                if (mp != null) {
                    mediaProjection = mp
                    val ir = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
                    imageReader = ir
                    virtualDisplay = mp.createVirtualDisplay(
                        "NextyMacroImgCap",
                        screenW, screenH, screenDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        ir.surface, null, null
                    )
                }
            } catch (_: Exception) {}
        }
        return START_STICKY
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun showMarker() {
        removeMarker()
        val v = LayoutInflater.from(this).inflate(R.layout.overlay_crosshair, null)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW / 2 - 80).coerceAtLeast(20)
            y = (screenH / 2 - 60).coerceAtLeast(20)
        }
        setupDrag(v, p)

        v.findViewById<Button>(R.id.btnDoSnap).setOnClickListener {
            val halfW = if (v.width > 0) v.width / 2 else 70
            val halfH = if (v.height > 0) v.height / 2 else 45
            val cx = (p.x + halfW).coerceIn(24, (screenW - 24).coerceAtLeast(24))
            val cy = (p.y + halfH).coerceIn(24, (screenH - 24).coerceAtLeast(24))

            val frame = captureScreenBitmap()
            val cropped = if (frame != null) {
                val x0 = (cx - 55).coerceIn(0, (frame.width - 24).coerceAtLeast(0))
                val y0 = (cy - 35).coerceIn(0, (frame.height - 24).coerceAtLeast(0))
                val w = 110.coerceAtMost(frame.width - x0).coerceAtLeast(24)
                val h = 70.coerceAtMost(frame.height - y0).coerceAtLeast(24)
                val b = Bitmap.createBitmap(frame, x0, y0, w, h)
                frame.recycle()
                b
            } else {
                // Fallback bitmap kecil bila frame layar belum tersedia agar draft tetap tersimpan & bisa di-RUN
                Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.RED)
                }
            }

            if (replaceMode && selectedIndex in drafts.indices) {
                val target = drafts[selectedIndex]
                saveBitmapToFile(cropped, target.file)
                target.bitmap.recycle()
                target.bitmap = cropped
                removeMarker()
                updateSlotLabel()
                txtInfo.text = "Draft #${selectedIndex + 1} diganti! Tekan ▶ RUN"
            } else {
                val outFile = File(draftsDir, "draft_${System.currentTimeMillis()}.png")
                saveBitmapToFile(cropped, outFile)
                drafts.add(DraftItem(outFile, cropped))
                selectedIndex = drafts.size - 1
                removeMarker()
                updateSlotLabel()
                txtInfo.text = "Draft #${selectedIndex + 1} tersimpan! Tekan ▶ RUN"
            }
            replaceMode = false
        }

        v.findViewById<Button>(R.id.btnCancelSnap).setOnClickListener {
            replaceMode = false
            removeMarker()
            txtInfo.text = "Batal"
        }

        markerView = v
        markerParams = p
        windowManager.addView(v, p)
    }

    private fun removeMarker() {
        markerView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        markerView = null
        markerParams = null
    }

    private val searchAndClickLoop = object : Runnable {
        override fun run() {
            if (!isRunning) return
            val acc = MacroAccessibilityService.instance
            if (drafts.isEmpty() || acc == null) {
                txtInfo.text = if (acc == null) "Accessibility OFF!" else "Draft kosong"
                handler.postDelayed(this, 600L)
                return
            }

            val frame = captureScreenBitmap()
            if (frame != null) {
                var clickedSlot: Int? = null
                var tapX = 0f
                var tapY = 0f

                for (idx in drafts.indices) {
                    val found = findBitmapCenter(frame, drafts[idx].bitmap)
                    if (found != null) {
                        clickedSlot = idx + 1
                        tapX = found.first
                        tapY = found.second
                        break
                    }
                }
                frame.recycle()

                if (clickedSlot != null) {
                    clickCount++
                    acc.performTap(tapX, tapY, 65L)
                    txtInfo.text = "Draft #$clickedSlot MUNCUL! Klik #$clickCount"
                    handler.postDelayed(this, 750L)
                    return
                } else {
                    txtInfo.text = "Scan... belum muncul (Klik: $clickCount)"
                }
            } else {
                // Jika frame layar belum masuk, tetap jalankan scan status tanpa macet
                txtInfo.text = "Menunggu frame layar... (${drafts.size} draft)"
            }

            handler.postDelayed(this, 450L)
        }
    }

    private fun findBitmapCenter(screen: Bitmap, tpl: Bitmap): Pair<Float, Float>? {
        val tw = tpl.width
        val th = tpl.height
        val sw = screen.width
        val sh = screen.height
        if (tw <= 0 || th <= 0 || sw < tw || sh < th) return null

        val step = 12
        val minSimilarity = 0.85

        val sampleOffsets = listOf(
            Pair(0, 0),
            Pair((tw - 1).coerceAtLeast(0), 0),
            Pair(0, (th - 1).coerceAtLeast(0)),
            Pair((tw - 1).coerceAtLeast(0), (th - 1).coerceAtLeast(0)),
            Pair(tw / 2, th / 2)
        )
        val tplColors = sampleOffsets.map { tpl.getPixel(it.first, it.second) }

        var bestScore = -1.0
        var bestCenter: Pair<Float, Float>? = null

        var y = 0
        while (y <= sh - th) {
            var x = 0
            while (x <= sw - tw) {
                var matchedSamples = 0
                for (i in sampleOffsets.indices) {
                    val (ox, oy) = sampleOffsets[i]
                    val scrPx = screen.getPixel(x + ox, y + oy)
                    val tplPx = tplColors[i]
                    val diff = abs(Color.red(scrPx) - Color.red(tplPx)) +
                        abs(Color.green(scrPx) - Color.green(tplPx)) +
                        abs(Color.blue(scrPx) - Color.blue(tplPx))
                    if (diff <= 75) {
                        matchedSamples++
                    }
                }
                val sim = matchedSamples.toDouble() / sampleOffsets.size.toDouble()
                if (sim > bestScore) {
                    bestScore = sim
                    bestCenter = Pair((x + tw / 2).toFloat(), (y + th / 2).toFloat())
                }
                x += step
            }
            y += step
        }

        return if (bestScore >= minSimilarity) bestCenter else null
    }

    private fun stopSearchLoop() {
        isRunning = false
        handler.removeCallbacks(searchAndClickLoop)
        btnRun.text = "▶ RUN"
        txtInfo.text = "STOP (Total klik: $clickCount)"
    }

    private fun saveBitmapToFile(bmp: Bitmap, outFile: File) {
        try {
            FileOutputStream(outFile).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } catch (_: Exception) {}
    }

    private fun loadDraftsFromDisk() {
        drafts.forEach { it.bitmap.recycle() }
        drafts.clear()
        val files = draftsDir.listFiles { f -> f.isFile && f.name.endsWith(".png") }
            ?.sortedBy { it.name } ?: emptyList()
        for (f in files) {
            val bmp = BitmapFactory.decodeFile(f.absolutePath)
            if (bmp != null) {
                drafts.add(DraftItem(f, bmp))
            }
        }
        selectedIndex = 0
    }

    private fun updateSlotLabel() {
        if (drafts.isEmpty()) {
            txtDraftSlot.text = "Draft 0/0"
        } else {
            selectedIndex = selectedIndex.coerceIn(0, drafts.size - 1)
            txtDraftSlot.text = "Draft ${selectedIndex + 1}/${drafts.size}"
        }
    }

    private fun captureScreenBitmap(): Bitmap? {
        val img = imageReader?.acquireLatestImage() ?: return null
        return try {
            val plane = img.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenW
            val fullBmp = Bitmap.createBitmap(
                screenW + rowPadding / pixelStride,
                screenH,
                Bitmap.Config.ARGB_8888
            )
            fullBmp.copyPixelsFromBuffer(buffer)
            val clean = Bitmap.createBitmap(fullBmp, 0, 0, screenW, screenH)
            fullBmp.recycle()
            clean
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
            val ch = NotificationChannel(chId, "NextyMacro Image Click", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, chId)
                .setContentTitle("NextyMacro Image Click")
                .setContentText("Mendeteksi gambar target di layar")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("NextyMacro Image Click")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }
        startForeground(101, notif)
    }

    override fun onDestroy() {
        stopSearchLoop()
        removeMarker()
        drafts.forEach { it.bitmap.recycle() }
        drafts.clear()
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        if (::bubbleView.isInitialized) {
            try { windowManager.removeView(bubbleView) } catch (_: Exception) {}
        }
        super.onDestroy()
    }
}
