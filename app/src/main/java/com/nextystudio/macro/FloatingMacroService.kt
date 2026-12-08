package com.nextystudio.macro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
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
import org.json.JSONObject

class FloatingMacroService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: View
    private lateinit var txtInfo: TextView
    private lateinit var txtStepsPreview: TextView
    private lateinit var btnRun: Button
    private lateinit var btnRec: Button

    private var markerView: View? = null
    private var markerParams: WindowManager.LayoutParams? = null

    private var isRecording = false
    private var isRunningLoop = false
    private var loopCount = 0
    private var lastEventTimeMs = 0L
    private var swipeStartX: Float? = null
    private var swipeStartY: Float? = null

    private val tempSteps = mutableListOf<JSONObject>()
    private var activeSteps = listOf<JSONObject>()
    private val handler = Handler(Looper.getMainLooper())

    private var screenW = 1080
    private var screenH = 1920

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotif()

        val dm = resources.displayMetrics
        screenW = dm.widthPixels
        screenH = dm.heightPixels

        loadSavedSteps()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        bubbleView = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        txtInfo = bubbleView.findViewById(R.id.txtInfo)
        txtStepsPreview = bubbleView.findViewById(R.id.txtStepsPreview)
        btnRun = bubbleView.findViewById(R.id.btnRunLoop)
        btnRec = bubbleView.findViewById(R.id.btnRec)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 200
        }

        setupDrag(bubbleView, params)
        windowManager.addView(bubbleView, params)
        refreshPreviewText()

        btnRec.setOnClickListener {
            if (isRunningLoop) stopLoop()
            isRecording = true
            tempSteps.clear()
            swipeStartX = null
            swipeStartY = null
            lastEventTimeMs = System.currentTimeMillis()
            btnRec.text = "⏺ REC..."
            showMarker()
            txtInfo.text = "Geser ✚ ke tombol -> tekan + TAP (atau + SWIPE 2x)"
            refreshPreviewText()
        }

        bubbleView.findViewById<Button>(R.id.btnSaveRec).setOnClickListener {
            isRecording = false
            btnRec.text = "⏺ REC"
            removeMarker()
            if (tempSteps.isNotEmpty()) {
                activeSteps = tempSteps.toList()
                saveStepsToPrefs(activeSteps)
                txtInfo.text = "Tersimpan! Tekan ▶ RUN untuk mengulang"
            } else {
                txtInfo.text = "Belum ada langkah! Tekan REC lalu + TAP"
            }
            refreshPreviewText()
        }

        bubbleView.findViewById<Button>(R.id.btnDelRec).setOnClickListener {
            if (isRunningLoop) stopLoop()
            if (isRecording) {
                tempSteps.clear()
                swipeStartX = null
                swipeStartY = null
                lastEventTimeMs = System.currentTimeMillis()
                txtInfo.text = "Draft dihapus. Geser ✚ lalu rekam ulang"
                refreshPreviewText()
            } else {
                activeSteps = emptyList()
                tempSteps.clear()
                saveStepsToPrefs(emptyList())
                txtInfo.text = "Rekaman dihapus! Tekan REC untuk ganti baru"
                refreshPreviewText()
            }
        }

        btnRun.setOnClickListener {
            if (isRunningLoop) {
                stopLoop()
            } else {
                if (activeSteps.isEmpty()) loadSavedSteps()
                if (activeSteps.isEmpty()) {
                    txtInfo.text = "Kosong! Tekan REC -> + TAP -> SAVE dulu"
                    return@setOnClickListener
                }
                isRecording = false
                btnRec.text = "⏺ REC"
                removeMarker()
                isRunningLoop = true
                loopCount = 0
                btnRun.text = "■ STOP"
                runStepAt(0)
            }
        }

        bubbleView.findViewById<Button>(R.id.btnCloseAll).setOnClickListener {
            stopSelf()
        }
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
            x = screenW / 2 - 75
            y = screenH / 2 - 75
        }
        setupDrag(v, p)

        v.findViewById<Button>(R.id.btnCaptureTap).setOnClickListener {
            val now = System.currentTimeMillis()
            val waitMs = (now - lastEventTimeMs).coerceIn(150L, 5000L)
            lastEventTimeMs = now

            if (tempSteps.isNotEmpty()) {
                tempSteps.add(JSONObject().put("type", "sleep").put("ms", waitMs))
            }
            val tx = (p.x + v.width / 2).coerceIn(1, screenW - 1)
            val ty = (p.y + v.height / 2).coerceIn(1, screenH - 1)
            tempSteps.add(JSONObject().put("type", "tap").put("x", tx).put("y", ty))
            txtInfo.text = "Tambah TAP ($tx, $ty). Lanjut atau tekan SAVE"
            refreshPreviewText()
        }

        v.findViewById<Button>(R.id.btnCaptureSwipe).setOnClickListener {
            val sx = (p.x + v.width / 2).coerceIn(1, screenW - 1).toFloat()
            val sy = (p.y + v.height / 2).coerceIn(1, screenH - 1).toFloat()
            if (swipeStartX == null || swipeStartY == null) {
                swipeStartX = sx
                swipeStartY = sy
                txtInfo.text = "Awal SWIPE (${sx.toInt()},${sy.toInt()}). Geser ✚ lalu tekan + SWIPE"
            } else {
                val now = System.currentTimeMillis()
                val waitMs = (now - lastEventTimeMs).coerceIn(150L, 5000L)
                lastEventTimeMs = now
                if (tempSteps.isNotEmpty()) {
                    tempSteps.add(JSONObject().put("type", "sleep").put("ms", waitMs))
                }
                tempSteps.add(
                    JSONObject()
                        .put("type", "swipe")
                        .put("x1", swipeStartX)
                        .put("y1", swipeStartY)
                        .put("x2", sx)
                        .put("y2", sy)
                        .put("ms", 300)
                )
                swipeStartX = null
                swipeStartY = null
                txtInfo.text = "Tambah SWIPE -> (${sx.toInt()},${sy.toInt()}). Lanjut atau SAVE"
                refreshPreviewText()
            }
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

    private fun refreshPreviewText() {
        val src = if (isRecording) tempSteps else activeSteps
        val items = mutableListOf<String>()
        var idx = 1
        for (s in src) {
            when (s.optString("type")) {
                "tap" -> {
                    items.add("#$idx TAP(${s.optInt("x")},${s.optInt("y")})")
                    idx++
                }
                "swipe" -> {
                    items.add("#$idx SWIPE(${s.optInt("x1")},${s.optInt("y1")}->${s.optInt("x2")},${s.optInt("y2")})")
                    idx++
                }
            }
        }
        val prefix = if (isRecording) "Draft (${items.size}): " else "Tersimpan (${items.size}): "
        txtStepsPreview.text = if (items.isEmpty()) "Langkah: (kosong)" else prefix + items.joinToString(" | ")
    }

    private fun runStepAt(index: Int) {
        if (!isRunningLoop) return
        val acc = MacroAccessibilityService.instance
        if (acc == null) {
            txtInfo.text = "Aktifkan Accessibility dulu!"
            handler.postDelayed({ runStepAt(index) }, 1000L)
            return
        }

        if (activeSteps.isEmpty()) {
            stopLoop()
            return
        }

        if (index >= activeSteps.size) {
            loopCount++
            runStepAt(0)
            return
        }

        val step = activeSteps[index]
        val type = step.optString("type")
        var nextWait = 120L

        when (type) {
            "tap" -> {
                val x = step.optDouble("x", 540.0).toFloat()
                val y = step.optDouble("y", 1000.0).toFloat()
                acc.performTap(x, y, 60L)
                txtInfo.text = "LOOP #${loopCount + 1} | TAP (${x.toInt()},${y.toInt()})"
            }
            "swipe" -> {
                acc.performSwipe(
                    step.optDouble("x1", 540.0).toFloat(),
                    step.optDouble("y1", 1300.0).toFloat(),
                    step.optDouble("x2", 540.0).toFloat(),
                    step.optDouble("y2", 800.0).toFloat(),
                    step.optLong("ms", 300L)
                )
                txtInfo.text = "LOOP #${loopCount + 1} | SWIPE"
                nextWait = 260L
            }
            "sleep" -> {
                nextWait = step.optLong("ms", 300L).coerceIn(80L, 10000L)
            }
        }

        handler.postDelayed({ runStepAt(index + 1) }, nextWait)
    }

    private fun stopLoop() {
        isRunningLoop = false
        handler.removeCallbacksAndMessages(null)
        btnRun.text = "▶ RUN"
        txtInfo.text = "STOP (Selesai $loopCount putaran)"
    }

    private fun saveStepsToPrefs(list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        getSharedPreferences("nexty_macro", Context.MODE_PRIVATE)
            .edit()
            .putString("recorded_steps", arr.toString())
            .apply()
    }

    private fun loadSavedSteps() {
        val raw = getSharedPreferences("nexty_macro", Context.MODE_PRIVATE)
            .getString("recorded_steps", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            out.add(arr.getJSONObject(i))
        }
        activeSteps = out
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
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
            val ch = NotificationChannel(chId, "NextyMacro Recorder", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, chId)
                .setContentTitle("NextyMacro Recorder")
                .setContentText("Record, Del, Save & Loop aktif")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("NextyMacro Recorder")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }
        startForeground(101, notif)
    }

    override fun onDestroy() {
        stopLoop()
        removeMarker()
        if (::bubbleView.isInitialized) {
            try { windowManager.removeView(bubbleView) } catch (_: Exception) {}
        }
        super.onDestroy()
    }
}
