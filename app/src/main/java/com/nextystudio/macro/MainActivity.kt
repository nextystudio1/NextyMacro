package com.nextystudio.macro

import android.content.Context
import android.content.Intent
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

class MainActivity : AppCompatActivity() {

    private lateinit var txtStatus: TextView
    private lateinit var edtBlocks: EditText

    private val defaultJson = """
[
  {
    "name": "Klik Tombol Serang",
    "enabled": true,
    "condition": { "type": "pixel", "x": 930, "y": 1760, "rgb": [220, 70, 70], "tol": 25 },
    "actions": [
      { "type": "tap", "x": 930, "y": 1760 }
    ]
  },
  {
    "name": "Tap Lanjut Dialog",
    "enabled": true,
    "condition": { "type": "pixel", "x": 540, "y": 1520, "rgb": [240, 240, 240], "tol": 22 },
    "actions": [
      { "type": "tap", "x": 540, "y": 1520 }
    ]
  }
]
    """.trimIndent()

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
        Toast.makeText(this, "Floating Bubble NextyMacro aktif!", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        txtStatus = findViewById(R.id.txtStatus)
        edtBlocks = findViewById(R.id.edtBlocksJson)

        val prefs = getSharedPreferences("nexty_macro", Context.MODE_PRIVATE)
        edtBlocks.setText(prefs.getString("blocks_json", defaultJson))

        findViewById<Button>(R.id.btnOverlayPerm).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                startActivity(i)
            } else {
                Toast.makeText(this, "Izin Overlay sudah aktif", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnAccPerm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnSaveBlocks).setOnClickListener {
            prefs.edit().putString("blocks_json", edtBlocks.text.toString()).apply()
            Toast.makeText(this, "Blok makro disimpan!", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnLaunchBubble).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Aktifkan izin Overlay dulu (Langkah 1)", Toast.LENGTH_SHORT).show()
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
        txtStatus.text = "Overlay: $ov | Accessibility: $ac"
    }
}
