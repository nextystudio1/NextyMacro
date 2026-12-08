package com.nextystudio.macro

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var txtStatus: TextView
    private lateinit var edtBlocks: EditText

    private val defaultJson = """
[
  {
    "name": "Auto Tap Utama",
    "enabled": true,
    "condition": { "type": "always" },
    "actions": [
      { "type": "tap", "x": 540, "y": 1200, "ms": 60 },
      { "type": "sleep", "ms": 400 }
    ]
  }
]
    """.trimIndent()

    private val presetRpgJson = """
[
  {
    "name": "Serang / Aksi RPG",
    "enabled": true,
    "condition": { "type": "always" },
    "actions": [
      { "type": "tap", "x": 920, "y": 1720, "ms": 60 },
      { "type": "sleep", "ms": 350 }
    ]
  },
  {
    "name": "Geser Pandangan / Gerak",
    "enabled": false,
    "condition": { "type": "always" },
    "actions": [
      { "type": "swipe", "x1": 350, "y1": 1500, "x2": 650, "y2": 1500, "ms": 280 },
      { "type": "sleep", "ms": 500 }
    ]
  }
]
    """.trimIndent()

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val svc = Intent(this, FloatingMacroService::class.java).apply {
            putExtra("resultCode", res.resultCode)
            putExtra("data", res.data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc)
        } else {
            startService(svc)
        }
        Toast.makeText(this, "Floating Bubble NextyMacro FINAL aktif!", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        txtStatus = findViewById(R.id.txtStatus)
        edtBlocks = findViewById(R.id.edtBlocksJson)

        val prefs = getSharedPreferences("nexty_macro", Context.MODE_PRIVATE)
        edtBlocks.setText(prefs.getString("blocks_json", defaultJson))

        findViewById<Button>(R.id.btnOverlayPerm).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Toast.makeText(this, "Overlay sudah aktif", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnAccPerm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnPresetRpg).setOnClickListener {
            edtBlocks.setText(presetRpgJson)
            prefs.edit().putString("blocks_json", presetRpgJson).apply()
            Toast.makeText(this, "Preset RPG dimuat!", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnAddBlock).setOnClickListener {
            val name = findViewById<EditText>(R.id.edtBlkName).text.toString().trim().ifEmpty { "Blok Aksi" }
            val cType = findViewById<EditText>(R.id.edtCondType).text.toString().trim().ifEmpty { "always" }
            val aType = findViewById<EditText>(R.id.edtActType).text.toString().trim().ifEmpty { "tap" }
            val x = findViewById<EditText>(R.id.edtTapX).text.toString().toIntOrNull() ?: 540
            val y = findViewById<EditText>(R.id.edtTapY).text.toString().toIntOrNull() ?: 1200
            val delayMs = findViewById<EditText>(R.id.edtDelayMs).text.toString().toLongOrNull() ?: 400L
            val tol = findViewById<EditText>(R.id.edtTol).text.toString().toIntOrNull() ?: 25
            val rgbParts = findViewById<EditText>(R.id.edtRgb).text.toString().split(",").mapNotNull { it.trim().toIntOrNull() }

            try {
                val arr = JSONArray(edtBlocks.text.toString())
                val condObj = JSONObject().put("type", cType)
                if ((cType == "pixel" || cType == "not_pixel") && rgbParts.size >= 3) {
                    condObj.put("x", x)
                    condObj.put("y", y)
                    condObj.put("rgb", JSONArray(listOf(rgbParts[0], rgbParts[1], rgbParts[2])))
                    condObj.put("tol", tol)
                }

                val actObj = JSONObject().put("type", aType)
                when (aType) {
                    "swipe" -> actObj.put("x1", x).put("y1", y + 250).put("x2", x).put("y2", y - 250).put("ms", 300)
                    "hold" -> actObj.put("x", x).put("y", y).put("ms", 700)
                    else -> actObj.put("x", x).put("y", y).put("ms", 60)
                }

                val blkObj = JSONObject()
                    .put("name", name)
                    .put("enabled", true)
                    .put("condition", condObj)
                    .put("actions", JSONArray().put(actObj).put(JSONObject().put("type", "sleep").put("ms", delayMs)))

                arr.put(blkObj)
                val formatted = arr.toString(2)
                edtBlocks.setText(formatted)
                prefs.edit().putString("blocks_json", formatted).apply()
                Toast.makeText(this, "Blok '$name' ditambahkan!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Error JSON: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnSaveBlocks).setOnClickListener {
            prefs.edit().putString("blocks_json", edtBlocks.text.toString()).apply()
            Toast.makeText(this, "Blok tersimpan!", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnLaunchBubble).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Aktifkan Overlay dulu (Tombol 1)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.edit().putString("blocks_json", edtBlocks.text.toString()).apply()
            val projMgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            captureLauncher.launch(projMgr.createScreenCaptureIntent())
        }
    }

    override fun onResume() {
        super.onResume()
        val ov = if (Settings.canDrawOverlays(this)) "AKTIF" else "BELUM"
        val ac = if (MacroAccessibilityService.instance != null) "AKTIF" else "BELUM"
        val prefs = getSharedPreferences("nexty_macro", Context.MODE_PRIVATE)
        val px = prefs.getInt("picked_x", -1)
        val py = prefs.getInt("picked_y", -1)
        val prgb = prefs.getString("picked_rgb", "") ?: ""
        if (px >= 0 && py >= 0) {
            findViewById<EditText>(R.id.edtTapX).setText(px.toString())
            findViewById<EditText>(R.id.edtTapY).setText(py.toString())
            if (prgb.isNotEmpty()) findViewById<EditText>(R.id.edtRgb).setText(prgb)
        }
        txtStatus.text = "Overlay: $ov | Accessibility: $ac"
    }
}
