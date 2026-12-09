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
import android.graphics.Point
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

    private data class DraftItem(val id: Long, val file: File, var bitmap: Bitmap)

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
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        screenDpi = dm.densityDpi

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
            if (mediaProjection == null) {
                txtInfo.text = "Buka NextyMacro lalu tekan tombol 3 (izin layar)"
                return@setOnClickListener
            }
            replaceMode = false
            showMarker()
            txtInfo.text = "Geser [ ✚ ] lalu tekan AMBIL IMG (tambah draft baru)"
        }

        bubbleView.findViewById<Button>(R.id.btnReplaceDraft).setOnClickListener {
            if (isRunning) stopSearchLoop()
            if (drafts.isEmpty() || selectedIndex !in drafts.indices) {
                txtInfo.text = "Belum ada draft untuk diganti. Tekan + SNAP dulu"
                return@setOnClickListener
            }
            if (mediaProjection == null) {
                txtInfo.text = "Buka NextyMacro lalu tekan tombol 3 (izin layar)"
                return@setOnClickListener
            }
            replaceMode = true
            showMarker()
            txtInfo.text = "Geser [ ✚ ] lalu tekan AMBIL IMG (ganti Draft #${selectedIndex + 1})"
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
            txtInfo.text = "Draft #$removedNum dihapus! Draft lain tetap aman"
        }

        btnRun.setOnClickListener {
            if (isRunning) {
                stopSearchLoop()
            } else {
                if (drafts.isEmpty()) {
                    txtInfo.text = "Belum ada draft! Tekan + SNAP dulu"
                    return@setOnClickListener
                }
                if (mediaProjection == null || MacroAccessibilityService.instance == null) {
                    txtInfo.text = "Pastikan Overlay, Accessibility & Izin Layar aktif"
                    return@setOnClickListener
                }
                removeMarker()
                isRunning = true
                clickCount = 0
                btnRun.text = "■ STOP"
                txtInfo.text = "Scanning ${drafts.size} draft di layar..."
                handler.post(searchAndClickLoop)
            }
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
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mgr.getMediaProjection(code, data)
            imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "NextyMacroImgCap",
                screenW, screenH, screenDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, null
            )
            txtInfo.text = "Izin layar aktif! Siap kelola draft atau RUN"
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
            x = screenW / 2 - 80
            y = screenH / 2 - 60
        }
        setupDrag(v, p)

        v.findViewById<Button>(R.id.btnDoSnap).setOnClickListener {
            val frame = captureScreenBitmap()
            if (frame == null) {
                txtInfo.text = "Gagal ambil frame layar, coba lagi"
                return@setOnClickListener
            }
            val cx = (p.x + v.width / 2).coerceIn(0, frame.width - 1)
            val cy = (p.y + v.height / 2).coerceIn(0, frame.height - 1)
            val cropW = 110
            val cropH = 70
            val x0 = (cx - cropW / 2).coerceIn(0, (frame.width - 1).coerceAtLeast(0))
            val y0 = (cy - cropH / 2).coerceIn(0, (frame.height - 1).coerceAtLeast(0))
            val w = cropW.coerceAtMost(frame.width - x0).coerceAtLeast(16)
            val h = cropH.coerceAtMost(frame.height - y0).coerceAtLeast(16)

            val cropped = Bitmap.createBitmap(frame, x0, y0, w, h)
            frame.recycle()

            if (replaceMode && selectedIndex in drafts.indices) {
                val target = drafts[selectedIndex]
                saveBitmapToFile(cropped, target.file)
                target.bitmap.recycle()
                target.bitmap = cropped
                removeMarker()
                updateSlotLabel()
                txtInfo.text = "Draft #${selectedIndex + 1} berhasil diganti!"
            } else {
                val id = System.currentTimeMillis()
                val outFile = File(draftsDir, "draft_$id.png")
                saveBitmapToFile(cropped, outFile)
                drafts.add(DraftItem(id, outFile, cropped))
                selectedIndex = drafts.size - 1
                removeMarker()
                updateSlotLabel()
                txtInfo.text = "Draft #${selectedIndex + 1} ditambahkan!"
            }
            replaceMode = false
        }

        v.findViewById<Button>(R.id.btnCancelSnap).setOnClickListener {
            replaceMode = false
            removeMarker()
            txtInfo.text = "Batal ambil gambar"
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
                handler.postDelayed(this, 600L)
                return
            }

            val frame = captureScreenBitmap()
            if (frame != null) {
                var clickedSlot: Int? = null
                var clickedPt: Point? = null

                for (idx in drafts.indices) {
                    val found = findBitmapOnScreen(frame, drafts[idx].bitmap)
                    if (found != null) {
                        clickedSlot = idx + 1
                        clickedPt = found
                        break
                    }
                }
                frame.recycle()

                if (clickedSlot != null && clickedPt != null) {
                    clickCount++
                    acc.performTap(clickedPt.x.toFloat(), clickedPt.y.toFloat(), 65L)
                    txtInfo.text = "Draft #$clickedSlot MUNCUL! Klik #$clickCount"
                    handler.postDelayed(this, 750L)
                    return
                } else {
                    txtInfo.text = "Belum muncul (Klik: $clickCount)"
                }
            } else {
                txtInfo.text = "Menunggu frame layar..."
            }

            handler.postDelayed(this, 450L)
        }
    }

    private fun findBitmapOnScreen(screen: Bitmap, tpl: Bitmap): Point? {
        val tw = tpl.width
        val th = tpl.height
        val sw = screen.width
        val sh = screen.height
        if (tw <= 0 || th <= 0 || sw < tw || sh < th) return null

        val step = 12
        val minSimilarity = 0.85

        val samplePts = listOf(
            Point(0, 0),
            Point((tw - 1).coerceAtLeast(0), 0),
            Point(0, (th - 1).coerceAtLeast(0)),
            Point((tw - 1).coerceAtLeast(0), (th - 1).coerceAtLeast(0)),
            Point(tw / 2, th / 2)
        )
        val tplColors = samplePts.map { tpl.getPixel(it.x, it.y) }

        var bestScore = -1.0
        var bestCenter: Point? = null

        var y = 0
        while (y <= sh - th) {
            var x = 0
            while (x <= sw - tw) {
                var matchedSamples = 0
                for (i in samplePts.indices) {
                    val sp = samplePts[i]
                    val scrPx = screen.getPixel(x + sp.x, y + sp.y)
                    val tplPx = tplColors[i]
                    val diff = abs(Color.red(scrPx) - Color.red(tplPx)) +
                        abs(Color.green(scrPx) - Color.green(tplPx)) +
                        abs(Color.blue(scrPx) - Color.blue(tplPx))
                    if (diff <= 75) {
                        matchedSamples++
                    }
                }
                val sim = matchedSamples.toDouble() / samplePts.size.toDouble()
                if (sim > bestScore) {
                    bestScore = sim
                    bestCenter = Point(x + tw / 2, y + th / 2)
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
                drafts.add(DraftItem(f.lastModified(), f, bmp))
            }
        }
        selectedIndex = if (drafts.isEmpty()) 0 else 0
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
            val ch = NotificationChannel(chId, "NextyMacro Multi-Draft", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, chId)
                .setContentTitle("NextyMacro Multi-Draft")
                .setContentText("Kelola & jalankan draft gambar")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("NextyMacro Multi-Draft")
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
