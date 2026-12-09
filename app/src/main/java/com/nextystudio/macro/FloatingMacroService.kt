package com.nextystudio.macro

import android.app.*
import android.content.*
import android.content.res.Configuration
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

    private var boxView: View? = null
    private var panelView: View? = null
    private var boxW = 200
    private var boxH = 140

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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncMetrics(recreate = true)
    }

    private fun syncMetrics(recreate: Boolean) {
        val dm = resources.displayMetrics
        val nw = dm.widthPixels.coerceAtLeast(360)
        val nh = dm.heightPixels.coerceAtLeast(360)
        val ndpi = dm.densityDpi.coerceAtLeast(160)
        val changed = (nw != sw || nh != sh)
        sw = nw; sh = nh; sdpi = ndpi
        if (recreate && changed && mp != null) {
            try {
                vd?.release(); reader?.close()
                val ir = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 4)
                reader = ir
                vd = mp?.createVirtualDisplay("NextyCap", sw, sh, sdpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.surface, null, null)
            } catch (_: Exception) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        startFg()
        syncMetrics(recreate = false)
        loadDrafts()

        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        bubble = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        txtInfo = bubble.findViewById(R.id.txtInfo)
        txtSlot = bubble.findViewById(R.id.txtDraftSlot)
        btnRun = bubble.findViewById(R.id.btnRunImg)

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            ovType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 12; y = 120 }

        drag(bubble, p, allowCorner = true)
        wm.addView(bubble, p)
        updateSlot()

        bubble.findViewById<Button>(R.id.btnPrevDraft).setOnClickListener {
            if (drafts.isEmpty()) return@setOnClickListener
            slot = if (slot - 1 < 0) drafts.size - 1 else slot - 1; updateSlot()
            txtInfo.text = "Draft #${slot + 1}"
        }
        bubble.findViewById<Button>(R.id.btnNextDraft).setOnClickListener {
            if (drafts.isEmpty()) return@setOnClickListener
            slot = (slot + 1) % drafts.size; updateSlot()
            txtInfo.text = "Draft #${slot + 1}"
        }
        bubble.findViewById<Button>(R.id.btnSnapImg).setOnClickListener {
            if (running) stopLoop(); replaceMode = false; openSeparateSelector()
            txtInfo.text = "Atur kotak & tekan ✓"
        }
        bubble.findViewById<Button>(R.id.btnReplaceDraft).setOnClickListener {
            if (running) stopLoop()
            if (drafts.isEmpty()) { txtInfo.text = "Draft kosong"; return@setOnClickListener }
            replaceMode = true; openSeparateSelector()
            txtInfo.text = "Ganti Draft #${slot + 1} -> ✓"
        }
        bubble.findViewById<Button>(R.id.btnDelDraft).setOnClickListener {
            if (running) stopLoop(); closeSeparateSelector()
            if (drafts.isEmpty() || slot !in drafts.indices) return@setOnClickListener
            val item = drafts.removeAt(slot); item.bitmap.recycle(); item.file.delete()
            slot = if (drafts.isEmpty()) 0 else slot.coerceAtMost(drafts.size - 1); updateSlot()
            txtInfo.text = "Draft dihapus"
        }
        btnRun.setOnClickListener {
            if (running) { stopLoop(); return@setOnClickListener }
            if (drafts.isEmpty()) { txtInfo.text = "Ambil draft dulu"; return@setOnClickListener }
            if (MacroAccessibilityService.instance == null) { txtInfo.text = "Acc=NULL!"; return@setOnClickListener }
            syncMetrics(recreate = false)
            closeSeparateSelector(); running = true; clicks = 0; btnRun.text = "■ STOP"
            handler.removeCallbacksAndMessages(null); handler.post(loop)
        }
        bubble.findViewById<Button>(R.id.btnCloseAll).setOnClickListener { stopSelf() }
    }
EO
cd ~/NextyMacroAPK && cat << 'EOF' > app/src/main/java/com/nextystudio/macro/FloatingMacroService.kt
package com.nextystudio.macro

import android.app.*
import android.content.*
import android.content.res.Configuration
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

    private var boxView: View? = null
    private var panelView: View? = null
    private var boxW = 200
    private var boxH = 140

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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncMetrics(recreate = true)
    }

    private fun syncMetrics(recreate: Boolean) {
        val dm = resources.displayMetrics
        val nw = dm.widthPixels.coerceAtLeast(360)
        val nh = dm.heightPixels.coerceAtLeast(360)
        val ndpi = dm.densityDpi.coerceAtLeast(160)
        val changed = (nw != sw || nh != sh)
        sw = nw; sh = nh; sdpi = ndpi
        if (recreate && changed && mp != null) {
            try {
                vd?.release(); reader?.close()
                val ir = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 4)
                reader = ir
                vd = mp?.createVirtualDisplay("NextyCap", sw, sh, sdpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.surface, null, null)
            } catch (_: Exception) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        startFg()
        syncMetrics(recreate = false)
        loadDrafts()

        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        bubble = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        txtInfo = bubble.findViewById(R.id.txtInfo)
        txtSlot = bubble.findViewById(R.id.txtDraftSlot)
        btnRun = bubble.findViewById(R.id.btnRunImg)

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            ovType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 12; y = 120 }

        drag(bubble, p, allowCorner = true)
        wm.addView(bubble, p)
        updateSlot()

        bubble.findViewById<Button>(R.id.btnPrevDraft).setOnClickListener {
            if (drafts.isEmpty()) return@setOnClickListener
            slot = if (slot - 1 < 0) drafts.size - 1 else slot - 1; updateSlot()
            txtInfo.text = "Draft #${slot + 1}"
        }
        bubble.findViewById<Button>(R.id.btnNextDraft).setOnClickListener {
            if (drafts.isEmpty()) return@setOnClickListener
            slot = (slot + 1) % drafts.size; updateSlot()
            txtInfo.text = "Draft #${slot + 1}"
        }
        bubble.findViewById<Button>(R.id.btnSnapImg).setOnClickListener {
            if (running) stopLoop(); replaceMode = false; openSeparateSelector()
            txtInfo.text = "Atur kotak & tekan ✓"
        }
        bubble.findViewById<Button>(R.id.btnReplaceDraft).setOnClickListener {
            if (running) stopLoop()
            if (drafts.isEmpty()) { txtInfo.text = "Draft kosong"; return@setOnClickListener }
            replaceMode = true; openSeparateSelector()
            txtInfo.text = "Ganti Draft #${slot + 1} -> ✓"
        }
        bubble.findViewById<Button>(R.id.btnDelDraft).setOnClickListener {
            if (running) stopLoop(); closeSeparateSelector()
            if (drafts.isEmpty() || slot !in drafts.indices) return@setOnClickListener
            val item = drafts.removeAt(slot); item.bitmap.recycle(); item.file.delete()
            slot = if (drafts.isEmpty()) 0 else slot.coerceAtMost(drafts.size - 1); updateSlot()
            txtInfo.text = "Draft dihapus"
        }
        btnRun.setOnClickListener {
            if (running) { stopLoop(); return@setOnClickListener }
            if (drafts.isEmpty()) { txtInfo.text = "Ambil draft dulu"; return@setOnClickListener }
            if (MacroAccessibilityService.instance == null) { txtInfo.text = "Acc=NULL!"; return@setOnClickListener }
            syncMetrics(recreate = false)
            closeSeparateSelector(); running = true; clicks = 0; btnRun.text = "■ STOP"
            handler.removeCallbacksAndMessages(null); handler.post(loop)
        }
        bubble.findViewById<Button>(R.id.btnCloseAll).setOnClickListener { stopSelf() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        syncMetrics(recreate = false)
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
                    val ir = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 4)
                    reader = ir
                    vd = proj.createVirtualDisplay("NextyCap", sw, sh, sdpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.surface, null, null)
                    txtInfo.text = "Siap! +SNAP atau ▶RUN"
                }
            } catch (_: Exception) {}
        }
        return START_STICKY
    }

    private fun ovType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun openSeparateSelector() {
        closeSeparateSelector()
        syncMetrics(recreate = false)
        boxW = boxW.coerceIn(56, (sw * 3) / 4); boxH = boxH.coerceIn(56, (sh * 2) / 3)
        val bv = LayoutInflater.from(this).inflate(R.layout.overlay_box_only, null)
        val boxContainer = bv.findViewById<FrameLayout>(R.id.boxContainer)
        val handle = bv.findViewById<TextView>(R.id.boxResizeHandle)
        val bp = WindowManager.LayoutParams(boxW, boxH, ovType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = ((sw - boxW) / 2).coerceAtLeast(16); y = ((sh - boxH) / 4).coerceAtLeast(24) }
        val pv = LayoutInflater.from(this).inflate(R.layout.overlay_control_panel, null)
        val txtXY = pv.findViewById<TextView>(R.id.txtCoordXY); val txtWH = pv.findViewById<TextView>(R.id.txtSizeWH)
        val pp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, ovType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 16; y = ((sh * 3) / 5).coerceIn(16, (sh - 210).coerceAtLeast(16)) }

        fun syncBox() {
            boxContainer.layoutParams = FrameLayout.LayoutParams(boxW, boxH)
            bp.width = boxW; bp.height = boxH
            txtXY.text = "X: ${bp.x}  Y: ${bp.y}"; txtWH.text = "W: $boxW  H: $boxH"
            try { wm.updateViewLayout(bv, bp) } catch (_: Exception) {}
        }
        syncBox()

        var bix = 0; var biy = 0; var btx = 0f; var bty = 0f
        bv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { bix = bp.x; biy = bp.y; btx = e.rawX; bty = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    bp.x = (bix + (e.rawX - btx).toInt()).coerceIn(-boxW + 32, sw - 24)
                    bp.y = (biy + (e.rawY - bty).toInt()).coerceIn(-boxH + 32, sh - 24)
                    syncBox(); true
                }
                else -> false
            }
        }
        var startW = boxW; var startH = boxH; var rtx = 0f; var rty = 0f
        handle.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { v.parent?.requestDisallowInterceptTouchEvent(true); startW = boxW; startH = boxH; rtx = e.rawX; rty = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    boxW = (startW + (e.rawX - rtx).toInt()).coerceIn(56, sw - 24)
                    boxH = (startH + (e.rawY - rty).toInt()).coerceIn(56, sh - 24)
                    syncBox(); true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.parent?.requestDisallowInterceptTouchEvent(false); true }
                else -> false
            }
        }
        drag(pv, pp, allowCorner = true)

        fun captureBox(asNewDraft: Boolean) {
            val frame = snapFrame() ?: run { txtInfo.text = "Frame=NULL!"; return }
            val fwFrame = frame.width; val fhFrame = frame.height
            val sx = fwFrame.toFloat() / sw.toFloat(); val sy = fhFrame.toFloat() / sh.toFloat()
            val fx0 = (bp.x * sx).toInt().coerceIn(0, (fwFrame - 16).coerceAtLeast(0))
            val fy0 = (bp.y * sy).toInt().coerceIn(0, (fhFrame - 16).coerceAtLeast(0))
            val fw = (boxW * sx).toInt().coerceAtMost(fwFrame - fx0).coerceAtLeast(16)
            val fh = (boxH * sy).toInt().coerceAtMost(fhFrame - fy0).coerceAtLeast(16)
            val crop = Bitmap.createBitmap(frame, fx0, fy0, fw, fh); frame.recycle()
            if (!asNewDraft && replaceMode && slot in drafts.indices) {
                val t = drafts[slot]; saveBmp(crop, t.file); t.bitmap.recycle(); t.bitmap = crop
                closeSeparateSelector(); updateSlot(); txtInfo.text = "Draft #${slot + 1} diganti"
            } else {
                val f = File(dir, "draft_${System.currentTimeMillis()}.png"); saveBmp(crop, f)
                drafts.add(DraftItem(f, crop)); slot = drafts.size - 1
                closeSeparateSelector(); updateSlot(); txtInfo.text = "Draft #${slot + 1} tersimpan"
            }
            replaceMode = false
        }
        pv.findViewById<Button>(R.id.btnActionReplace).setOnClickListener { replaceMode = true; txtInfo.text = "Mode ganti -> ✓" }
        pv.findViewById<Button>(R.id.btnActionDup).setOnClickListener { captureBox(asNewDraft = true) }
        pv.findViewById<Button>(R.id.btnActionCancel).setOnClickListener { replaceMode = false; closeSeparateSelector(); txtInfo.text = "Batal" }
        pv.findViewById<Button>(R.id.btnActionConfirm).setOnClickListener { captureBox(asNewDraft = false) }
        boxView = bv; panelView = pv
        wm.addView(bv, bp); wm.addView(pv, pp)
    }

    private fun closeSeparateSelector() {
        boxView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panelView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        boxView = null; panelView = null
    }

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            val acc = MacroAccessibilityService.instance
            if (drafts.isEmpty() || acc == null) {
                txtInfo.text = if (acc == null) "Acc=NULL!" else "Draft kosong"
                if (running) handler.postDelayed(this, 350L); return
            }
            val frame = snapFrame()
            if (frame != null) {
                var hitSlot: Int? = null; var bestTap: Triple<Float, Float, Double>? = null; var maxSeen = 0.0
                for (i in drafts.indices) {
                    if (!running) break
                    val eval = evaluateBest(frame, drafts[i].bitmap)
                    if (eval.third > maxSeen) maxSeen = eval.third
                    if (eval.third >= 0.78 && (bestTap == null || eval.third > bestTap.third)) {
                        hitSlot = i + 1; bestTap = eval
                    }
                }
                frame.recycle()
                if (!running) return
                if (hitSlot != null && bestTap != null) {
                    clicks++
                    val okTap = acc.performTap(bestTap.first, bestTap.second, 45L)
                    txtInfo.text = if (okTap) "Klik #$clicks D#$hitSlot (${(bestTap.third * 100).toInt()}%)" else "Tap gagal!"
                    if (running) handler.postDelayed(this, 280L); return
                } else {
                    txtInfo.text = "Tidak ada (${(maxSeen * 100).toInt()}%) | Klik:$clicks"
                }
            } else {
                txtInfo.text = "Frame=NULL | Klik:$clicks"
            }
            if (running) handler.postDelayed(this, 160L)
        }
    }

    private fun evaluateBest(scr: Bitmap, tpl: Bitmap): Triple<Float, Float, Double> {
        val tw = tpl.width; val th = tpl.height; val sWidth = scr.width; val sHeight = scr.height
        if (tw < 6 || th < 6 || sWidth < tw || sHeight < th) return Triple(sw / 2f, sh / 2f, 0.0)
        val pts = ArrayList<Pair<Int, Int>>(16)
        for (gy in 1..4) for (gx in 1..4) {
            pts.add(Pair(((tw * gx) / 5).coerceIn(0, tw - 1), ((th * gy) / 5).coerceIn(0, th - 1)))
        }
        val cols = IntArray(pts.size) { idx -> tpl.getPixel(pts[idx].first, pts[idx].second) }
        fun scoreAt(cx: Int, cy: Int, tol: Int): Double {
            var ok = 0
            for (i in pts.indices) {
                val px = scr.getPixel(cx + pts[i].first, cy + pts[i].second); val c = cols[i]
                if (abs(Color.red(px) - Color.red(c)) + abs(Color.green(px) - Color.green(c)) + abs(Color.blue(px) - Color.blue(c)) <= tol) ok++
            }
            return ok.toDouble() / pts.size
        }
        var best = 0.0; var bestX = 0; var bestY = 0
        var y = 0
        while (y <= sHeight - th) {
            var x = 0
            while (x <= sWidth - tw) {
                val sim = scoreAt(x, y, 75)
                if (sim > best) { best = sim; bestX = x; bestY = y }
                x += 5
            }
            y += 5
        }
        var fineBest = -1.0; var fineX = bestX; var fineY = bestY
        for (ry in (bestY - 8).coerceAtLeast(0)..(bestY + 8).coerceAtMost(sHeight - th)) {
            for (rx in (bestX - 8).coerceAtLeast(0)..(bestX + 8).coerceAtMost(sWidth - tw)) {
                val fSim = scoreAt(rx, ry, 60)
                if (fSim > fineBest) { fineBest = fSim; fineX = rx; fineY = ry }
            }
        }
        val finalScore = if (fineBest > best) fineBest else best
        if (finalScore < 0.78) return Triple(sw / 2f, sh / 2f, finalScore)
        return Triple(
            (((fineX + tw * 0.5f) / sWidth.toFloat()) * sw.toFloat()).coerceIn(1f, (sw - 1).toFloat()),
            (((fineY + th * 0.5f) / sHeight.toFloat()) * sh.toFloat()).coerceIn(1f, (sh - 1).toFloat()),
            finalScore
        )
    }

    private fun stopLoop() { running = false; handler.removeCallbacksAndMessages(null); btnRun.text = "▶ RUN"; txtInfo.text = "STOP (Klik:$clicks)" }
    private fun saveBmp(b: Bitmap, f: File) { try { FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (_: Exception) {} }
    private fun loadDrafts() {
        drafts.forEach { it.bitmap.recycle() }; drafts.clear()
        dir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.sortedBy { it.name }?.forEach { f ->
            BitmapFactory.decodeFile(f.absolutePath)?.let { drafts.add(DraftItem(f, it)) }
        }
        slot = 0
    }
    private fun updateSlot() { txtSlot.text = if (drafts.isEmpty()) "Draft 0/0" else { slot = slot.coerceIn(0, drafts.size - 1); "Draft ${slot + 1}/${drafts.size}" } }
    private fun snapFrame(): Bitmap? {
        val img = reader?.acquireLatestImage() ?: reader?.acquireNextImage() ?: return null
        return try {
            val pl = img.planes[0]; val buf = pl.buffer; val w = img.width.coerceAtLeast(1); val h = img.height.coerceAtLeast(1)
            val rowStride = pl.rowStride; val pixelStride = pl.pixelStride.coerceAtLeast(1)
            val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val rowPixels = IntArray(w); val rowBytes = ByteArray(rowStride)
            buf.rewind()
            for (y in 0 until h) {
                if (buf.remaining() < rowStride) break
                buf.get(rowBytes, 0, rowStride)
                for (x in 0 until w) {
                    val idx = x * pixelStride
                    if (idx + 2 < rowStride) {
                        val r = rowBytes[idx].toInt() and 0xFF; val g = rowBytes[idx + 1].toInt() and 0xFF; val b = rowBytes[idx + 2].toInt() and 0xFF
                        val a = if (idx + 3 < rowStride) (rowBytes[idx + 3].toInt() and 0xFF) else 0xFF
                        rowPixels[x] = Color.argb(a, r, g, b)
                    }
                }
                outBmp.setPixels(rowPixels, 0, w, 0, y, w, 1)
            }
            outBmp
        } catch (_: Exception) { null } finally { img.close() }
    }
    private fun drag(v: View, p: WindowManager.LayoutParams, allowCorner: Boolean = false) {
        var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { ix = p.x; iy = p.y; tx = e.rawX; ty = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    val nx = ix + (e.rawX - tx).toInt(); val ny = iy + (e.rawY - ty).toInt()
                    p.x = if (allowCorner) nx.coerceIn(-60, sw) else nx.coerceIn(0, (sw - 80).coerceAtLeast(0))
                    p.y = if (allowCorner) ny.coerceIn(-60, sh) else ny.coerceIn(0, (sh - 80).coerceAtLeast(0))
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
            getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(id, "NextyMacro", NotificationManager.IMPORTANCE_LOW))
        }
        val n = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, id).setContentTitle("NextyMacro").setSmallIcon(android.R.drawable.ic_media_play).build()
        else @Suppress("DEPRECATION") Notification.Builder(this).setContentTitle("NextyMacro").setSmallIcon(android.R.drawable.ic_media_play).build()
        startForeground(101, n)
    }
    override fun onDestroy() {
        stopLoop(); closeSeparateSelector(); drafts.forEach { it.bitmap.recycle() }; drafts.clear()
        vd?.release(); reader?.close(); mp?.stop()
        if (::bubble.isInitialized) try { wm.removeView(bubble) } catch (_: Exception) {}
        super.onDestroy()
    }
}
