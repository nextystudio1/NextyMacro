package com.nextystudio.macro

import android.app.*
import android.content.*
import android.graphics.*
import android.hardware.display.*
import android.media.ImageReader
import android.media.projection.*
import android.os.*
import android.view.*
import android.widget.*
import java.io.*
import kotlin.math.abs

class FloatingMacroService : Service() {

    private data class DraftItem(val file: File, var bitmap: Bitmap)

    private lateinit var wm: WindowManager
    private lateinit var bubble: View
    private lateinit var txtInfo: TextView
    private lateinit var txtSlot: TextView
    private lateinit var btnRun: Button

    private var marker: View? = null
    private var markerParams: WindowManager.LayoutParams? = null
    private var boxW = 200
    private var boxH = 120

    private var mp: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null

    private var running = false
    private var replaceMode = false
    private var clicks = 0
    private var slot = 0
    private val drafts = mutableListOf<DraftItem>()
    private val handler = Handler(Looper.getMainLooper())

    private var sw = 1080
    private var sh = 1920
    private var sdpi = 320

    private val dir: File
        get() = File(filesDir, "drafts").apply { if (!exists()) mkdirs() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startFg()
        val dm = resources.displayMetrics
        sw = dm.widthPixels.coerceAtLeast(360)
        sh = dm.heightPixels.coerceAtLeast(640)
        sdpi = dm.densityDpi.coerceAtLeast(160)
        loadDrafts()

        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        bubble = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        txtInfo = bubble.findViewById(R.id.txtInfo)
        txtSlot = bubble.findViewById(R.id.txtDraftSlot)
        btnRun = bubble.findViewById(R.id.btnRunImg)

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            ovType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 12; y = 160 }

        drag(bubble, p, allowCorner = true)
        wm.addView(bubble, p)
        updateSlot()

        bubble.findViewById<Button>(R.id.btnPrevDraft).setOnClickListener {
            if (drafts.isEmpty()) return@setOnClickListener
            slot = if (slot - 1 < 0) drafts.size - 1 else slot - 1
            updateSlot()
            txtInfo.text = "Pilih Draft #${slot + 1}"
        }
        bubble.findViewById<Button>(R.id.btnNextDraft).setOnClickListener {
            if (drafts.isEmpty()) return@setOnClickListener
            slot = (slot + 1) % drafts.size
            updateSlot()
            txtInfo.text = "Pilih Draft #${slot + 1}"
        }
        bubble.findViewById<Button>(R.id.btnSnapImg).setOnClickListener {
            if (running) stopLoop()
            replaceMode = false
            openBox()
            txtInfo.text = "Geser kotak ke pojok/target & tarik ◢ lalu AMBIL"
        }
        bubble.findViewById<Button>(R.id.btnReplaceDraft).setOnClickListener {
            if (running) stopLoop()
            if (drafts.isEmpty()) { txtInfo.text = "Draft kosong"; return@setOnClickListener }
            replaceMode = true
            openBox()
            txtInfo.text = "Ganti Draft #${slot + 1}: atur kotak lalu AMBIL"
        }
        bubble.findViewById<Button>(R.id.btnDelDraft).setOnClickListener {
            if (running) stopLoop()
            closeBox()
            if (drafts.isEmpty() || slot !in drafts.indices) { txtInfo.text = "Tidak ada draft"; return@setOnClickListener }
            val num = slot + 1
            val item = drafts.removeAt(slot)
            item.bitmap.recycle()
            if (item.file.exists()) item.file.delete()
            slot = if (drafts.isEmpty()) 0 else slot.coerceAtMost(drafts.size - 1)
            updateSlot()
            txtInfo.text = "Draft #$num dihapus"
        }
        btnRun.setOnClickListener {
            if (running) { stopLoop(); return@setOnClickListener }
            if (drafts.isEmpty()) { txtInfo.text = "Tekan + SNAP -> AMBIL dulu"; return@setOnClickListener }
            if (MacroAccessibilityService.instance == null) { txtInfo.text = "Aktifkan Accessibility dulu"; return@setOnClickListener }
            closeBox()
            running = true
            clicks = 0
            btnRun.text = "■ STOP"
            txtInfo.text = "Scanning ${drafts.size} draft..."
            handler.post(loop)
        }
        bubble.findViewById<Button>(R.id.btnCloseAll).setOnClickListener { stopSelf() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("data", Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent?.getParcelableExtra("data")
        }
        if (code == Activity.RESULT_OK && data != null) {
            try {
                vd?.release(); reader?.close(); mp?.stop()
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val proj = mgr.getMediaProjection(code, data)
                if (proj != null) {
                    mp = proj
                    val ir = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 2)
                    reader = ir
                    vd = proj.createVirtualDisplay(
                        "NextyCap", sw, sh, sdpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.surface, null, null
                    )
                    txtInfo.text = "ScreenCap aktif! +SNAP atau ▶RUN"
                }
            } catch (_: Exception) {}
        }
        return START_STICKY
    }

    private fun ovType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun openBox() {
        closeBox()
        val v = LayoutInflater.from(this).inflate(R.layout.overlay_crosshair, null)
        val bar = v.findViewById<View>(R.id.barControls)
        val box = v.findViewById<FrameLayout>(R.id.boxTargetArea)
        val handle = v.findViewById<TextView>(R.id.handleResize)
        box.layoutParams = LinearLayout.LayoutParams(boxW, boxH)

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            ovType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (sw / 2 - boxW / 2).coerceAtLeast(0)
            y = (sh / 2 - boxH / 2).coerceAtLeast(0)
        }
        drag(v, p, allowCorner = true)

        var startW = boxW
        var startH = boxH
        var touchX = 0f
        var touchY = 0f
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startW = boxW
                    startH = boxH
                    touchX = e.rawX
                    touchY = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    boxW = (startW + (e.rawX - touchX).toInt()).coerceIn(40, (sw + 60).coerceAtLeast(120))
                    boxH = (startH + (e.rawY - touchY).toInt()).coerceIn(36, (sh + 60).coerceAtLeast(120))
                    box.layoutParams = LinearLayout.LayoutParams(boxW, boxH)
                    try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                    txtInfo.text = "Kotak: ${boxW}x${boxH}px"
                    true
                }
                else -> false
            }
        }

        v.findViewById<Button>(R.id.btnDoSnap).setOnClickListener {
            val frame = snapFrame() ?: run {
                txtInfo.text = "Frame belum siap! Buka app -> tekan tombol 3 dulu"
                return@setOnClickListener
            }

            val barH = if (bar.height > 0) bar.height else (36 * resources.displayMetrics.density).toInt()
            val w = (if (box.width > 0) box.width else boxW).coerceAtLeast(20)
            val h = (if (box.height > 0) box.height else boxH).coerceAtLeast(20)

            val leftOnScreen = p.x
            val topOnScreen = p.y + barH

            val scaleX = frame.width.toFloat() / sw.toFloat()
            val scaleY = frame.height.toFloat() / sh.toFloat()

            val fx0 = (leftOnScreen * scaleX).toInt().coerceIn(0, (frame.width - 1).coerceAtLeast(0))
            val fy0 = (topOnScreen * scaleY).toInt().coerceIn(0, (frame.height - 1).coerceAtLeast(0))
            val fw = (w * scaleX).toInt().coerceAtMost(frame.width - fx0).coerceAtLeast(16)
            val fh = (h * scaleY).toInt().coerceAtMost(frame.height - fy0).coerceAtLeast(16)

            val crop = Bitmap.createBitmap(frame, fx0, fy0, fw, fh)
            frame.recycle()

            if (replaceMode && slot in drafts.indices) {
                val t = drafts[slot]
                saveBmp(crop, t.file)
                t.bitmap.recycle()
                t.bitmap = crop
                closeBox()
                updateSlot()
                txtInfo.text = "Draft #${slot + 1} diganti (${fw}x${fh})"
            } else {
                val f = File(dir, "draft_${System.currentTimeMillis()}.png")
                saveBmp(crop, f)
                drafts.add(DraftItem(f, crop))
                slot = drafts.size - 1
                closeBox()
                updateSlot()
                txtInfo.text = "Draft #${slot + 1} tersimpan (${fw}x${fh})"
            }
            replaceMode = false
        }

        v.findViewById<Button>(R.id.btnCancelSnap).setOnClickListener {
            replaceMode = false
            closeBox()
            txtInfo.text = "Batal"
        }

        marker = v
        markerParams = p
        wm.addView(v, p)
    }

    private fun closeBox() {
        marker?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        marker = null
        markerParams = null
    }

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            val acc = MacroAccessibilityService.instance
            if (drafts.isEmpty() || acc == null) {
                txtInfo.text = if (acc == null) "Accessibility OFF!" else "Draft kosong"
                handler.postDelayed(this, 600L)
                return
            }
            val frame = snapFrame()
            if (frame != null) {
                var hit: Int? = null
                var tx = 0f
                var ty = 0f
                for (i in drafts.indices) {
                    val found = findCenter(frame, drafts[i].bitmap)
                    if (found != null) {
                        hit = i + 1
                        tx = found.first
                        ty = found.second
                        break
                    }
                }
                frame.recycle()
                if (hit != null) {
                    clicks++
                    acc.performTap(tx, ty, 75L)
                    txtInfo.text = "Draft #$hit pas! Klik #$clicks (${tx.toInt()},${ty.toInt()})"
                    handler.postDelayed(this, 1000L)
                    return
                } else {
                    txtInfo.text = "Belum muncul (Klik: $clicks)"
                }
            } else {
                txtInfo.text = if (mp == null) "Izin layar mati! Buka app -> tombol 3" else "Menunggu frame layar..."
            }
            handler.postDelayed(this, 450L)
        }
    }

    private fun findCenter(scr: Bitmap, tpl: Bitmap): Pair<Float, Float>? {
        val tw = tpl.width
        val th = tpl.height
        val sWidth = scr.width
        val sHeight = scr.height
        if (tw <= 0 || th <= 0 || sWidth < tw || sHeight < th) return null

        // Grid 4x4 (16 titik) di dalam area gambar target agar tidak mudah salah klik area lain
        val pts = mutableListOf<Pair<Int, Int>>()
        for (gy in 1..4) {
            for (gx in 1..4) {
                val px = ((tw * gx) / 5).coerceIn(0, tw - 1)
                val py = ((th * gy) / 5).coerceIn(0, th - 1)
                pts.add(Pair(px, py))
            }
        }
        val cols = pts.map { tpl.getPixel(it.first, it.second) }

        var best = -1.0
        var bestX = 0
        var bestY = 0

        val step = 6
        var y = 0
        while (y <= sHeight - th) {
            var x = 0
            while (x <= sWidth - tw) {
                var ok = 0
                for (i in pts.indices) {
                    val px = scr.getPixel(x + pts[i].first, y + pts[i].second)
                    val c = cols[i]
                    val diff = abs(Color.red(px) - Color.red(c)) +
                        abs(Color.green(px) - Color.green(c)) +
                        abs(Color.blue(px) - Color.blue(c))
                    if (diff <= 70) ok++
                }
                val sim = ok.toDouble() / pts.size
                if (sim > best) {
                    best = sim
                    bestX = x
                    bestY = y
                }
                x += step
            }
            y += step
        }

        if (best < 0.88) return null

        // Konversi titik tengah template dari koordinat bitmap frame ke koordinat layar sentuh asli
        val screenCenterX = ((bestX + tw / 2f) / sWidth.toFloat()) * sw.toFloat()
        val screenCenterY = ((bestY + th / 2f) / sHeight.toFloat()) * sh.toFloat()
        return Pair(
            screenCenterX.coerceIn(1f, (sw - 1).toFloat()),
            screenCenterY.coerceIn(1f, (sh - 1).toFloat())
        )
    }

    private fun stopLoop() {
        running = false
        handler.removeCallbacks(loop)
        btnRun.text = "▶ RUN"
        txtInfo.text = "STOP (Total klik: $clicks)"
    }

    private fun saveBmp(b: Bitmap, f: File) {
        try { FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (_: Exception) {}
    }

    private fun loadDrafts() {
        drafts.forEach { it.bitmap.recycle() }
        drafts.clear()
        dir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.sortedBy { it.name }?.forEach { f ->
            BitmapFactory.decodeFile(f.absolutePath)?.let { drafts.add(DraftItem(f, it)) }
        }
        slot = 0
    }

    private fun updateSlot() {
        txtSlot.text = if (drafts.isEmpty()) "Draft 0/0" else {
            slot = slot.coerceIn(0, drafts.size - 1)
            "Draft ${slot + 1}/${drafts.size}"
        }
    }

    private fun snapFrame(): Bitmap? {
        val img = reader?.acquireLatestImage() ?: return null
        return try {
            val pl = img.planes[0]
            val pad = pl.rowStride - pl.pixelStride * sw
            val full = Bitmap.createBitmap(sw + pad / pl.pixelStride, sh, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(pl.buffer)
            val clean = Bitmap.createBitmap(full, 0, 0, sw, sh)
            full.recycle()
            clean
        } catch (_: Exception) {
            null
        } finally {
            img.close()
        }
    }

    private fun drag(v: View, p: WindowManager.LayoutParams, allowCorner: Boolean = false) {
        var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { ix = p.x; iy = p.y; tx = e.rawX; ty = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    val nx = ix + (e.rawX - tx).toInt()
                    val ny = iy + (e.rawY - ty).toInt()
                    p.x = if (allowCorner) nx.coerceIn(-40, sw) else nx.coerceIn(0, (sw - 80).coerceAtLeast(0))
                    p.y = if (allowCorner) ny.coerceIn(-40, sh) else ny.coerceIn(0, (sh - 80).coerceAtLeast(0))
                    try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                    true
                }
                else -> false
            }
        }
    }

    private fun startFg() {
        val id = "nexty_macro_ch"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(id, "NextyMacro", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val n = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, id).setContentTitle("NextyMacro").setSmallIcon(android.R.drawable.ic_media_play).build()
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this).setContentTitle("NextyMacro").setSmallIcon(android.R.drawable.ic_media_play).build()
        }
        startForeground(101, n)
    }

    override fun onDestroy() {
        stopLoop(); closeBox(); drafts.forEach { it.bitmap.recycle() }; drafts.clear()
        vd?.release(); reader?.close(); mp?.stop()
        if (::bubble.isInitialized) try { wm.removeView(bubble) } catch (_: Exception) {}
        super.onDestroy()
    }
}
