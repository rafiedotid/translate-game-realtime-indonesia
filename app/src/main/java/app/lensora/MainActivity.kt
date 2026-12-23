package app.lensora

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup

class MainActivity : AppCompatActivity() {

    private val langs = listOf(
        "auto" to "Otomatis", "en" to "Inggris", "ja" to "Jepang",
        "ko" to "Korea", "zh" to "China"
    )
    private val targets = listOf(
        "id" to "Indonesia", "en" to "Inggris", "ja" to "Jepang",
        "ko" to "Korea", "zh" to "China", "ms" to "Melayu",
        "ar" to "Arab", "es" to "Spanyol", "fr" to "Prancis",
        "de" to "Jerman", "ru" to "Rusia", "th" to "Thailand",
        "vi" to "Vietnam", "hi" to "Hindi"
    )
    private lateinit var status: TextView

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val prefs = getSharedPreferences("prefs", Context.MODE_PRIVATE)
            val lang = prefs.getString("lang", "auto") ?: "auto"
            val mode = prefs.getString("mode", "realtime") ?: "realtime"
            val target = prefs.getString("target", "id") ?: "id"
            val engine = prefs.getString("engine", "mlkit") ?: "mlkit"
            val intent = Intent(this, OverlayService::class.java).apply {
                putExtra("resultCode", result.resultCode)
                putExtra("data", result.data)
                putExtra("lang", lang)
                putExtra("mode", mode)
                putExtra("target", target)
                putExtra("engine", engine)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            status.text = if (mode == "click")
                "Berjalan mode Klik. Buka game/manga/web-nya, ketuk tombol lensa sekali buat translate, ketuk lagi buat refresh, tekan lama buat berhenti."
            else
                "Berjalan mode Real time. Buka game/manga/web-nya, tombol lensa buat jeda/lanjut, tekan lama buat berhenti."
            moveTaskToBack(true)
        } else {
            status.text = "Izin rekam layar ditolak, translate belum jalan."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Izin notifikasi sengaja TIDAK diminta: Lensora tetap jalan
        // walau notifikasi ditolak/dimatikan user di Pengaturan.

        val dp = resources.displayMetrics.density
        fun Int.px() = (this * dp).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.px(), 32.px(), 24.px(), 24.px())
        }
        root.addView(TextView(this).apply {
            text = "Lensora"
            textSize = 28f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Translate layar real time buat game, manga/komik, web, dan aplikasi apa pun. Teks asing diterjemahkan langsung menimpa teks aslinya."
            textSize = 15f
            setPadding(0, 8.px(), 0, 20.px())
        })
        root.addView(TextView(this).apply { text = "Bahasa sumber"; textSize = 14f })
        val prefs = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        val group = ChipGroup(this).apply { isSingleSelection = true }
        for ((code, label) in langs) {
            group.addView(Chip(this).apply {
                text = label
                isCheckable = true
                isChecked = prefs.getString("lang", "auto") == code
                setOnClickListener {
                    prefs.edit().putString("lang", code).apply()
                    ensureOcrModel(code)
                }
            })
        }
        root.addView(group)
        root.addView(TextView(this).apply {
            text = "Mode"; textSize = 14f; setPadding(0, 16.px(), 0, 0)
        })
        val modeGroup = ChipGroup(this).apply { isSingleSelection = true }
        for ((code, label) in listOf(
            "realtime" to "Real time", "click" to "Klik (ketuk sekali)"
        )) {
            modeGroup.addView(Chip(this).apply {
                text = label
                isCheckable = true
                isChecked = (prefs.getString("mode", "realtime") ?: "realtime") == code
                setOnClickListener { prefs.edit().putString("mode", code).apply() }
            })
        }
        root.addView(modeGroup)
        root.addView(TextView(this).apply {
            text = "Translate ke"; textSize = 14f; setPadding(0, 16.px(), 0, 0)
        })
        val targetGroup = ChipGroup(this).apply { isSingleSelection = true }
        for ((code, label) in targets) {
            targetGroup.addView(Chip(this).apply {
                text = label
                isCheckable = true
                isChecked = (prefs.getString("target", "id") ?: "id") == code
                setOnClickListener { prefs.edit().putString("target", code).apply() }
            })
        }
        root.addView(targetGroup)
        root.addView(TextView(this).apply {
            text = "Mesin translate"; textSize = 14f; setPadding(0, 16.px(), 0, 0)
        })
        val engineGroup = ChipGroup(this).apply { isSingleSelection = true }
        for ((code, label) in listOf(
            "mlkit" to "ML Kit (offline)",
            "google" to "Google Translate (online)",
            "mymemory" to "MyMemory (online)",
            "libre" to "LibreTranslate (online)"
        )) {
            engineGroup.addView(Chip(this).apply {
                text = label
                isCheckable = true
                isChecked = (prefs.getString("engine", "mlkit") ?: "mlkit") == code
                setOnClickListener { prefs.edit().putString("engine", code).apply() }
            })
        }
        root.addView(engineGroup)
        root.addView(TextView(this).apply {
            text = "Mesin online butuh internet dan bisa kena limit; bila gagal otomatis " +
                "pindah ke ML Kit offline. LibreTranslate publik kadang wajib API key, " +
                "bila ditolak juga otomatis fallback ML Kit."
            textSize = 12f
            setPadding(0, 6.px(), 0, 0)
        })
        status = TextView(this).apply {
            textSize = 14f
            setPadding(0, 20.px(), 0, 12.px())
        }
        root.addView(status)
        root.addView(MaterialButton(this).apply {
            text = "1. Izinkan tampil di atas aplikasi lain"
            setOnClickListener {
                if (Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Sudah diizinkan", Toast.LENGTH_SHORT).show()
                } else {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        })
        root.addView(MaterialButton(this).apply {
            text = "2. Mulai translate"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    status.text = "Izinkan dulu tampil di atas aplikasi lain (tombol 1)."
                    return@setOnClickListener
                }
                val mpm = getSystemService(MediaProjectionManager::class.java)
                projectionLauncher.launch(mpm.createScreenCaptureIntent())
            }
        })
        root.addView(TextView(this).apply {
            text = "Model OCR + bahasa diunduh sekali saat pertama dipakai (butuh internet). " +
                "Sesudah itu translate jalan di HP tanpa internet. " +
                "Mode Real time: layar diterjemahkan terus. Mode Klik: ketuk tombol lensa sekali buat translate, ketuk lagi buat refresh. Tekan lama buat berhenti. " +
                "Notif mengganggu? Matikan notifikasi Lensora di Pengaturan, aplikasi tetap jalan. " +
                "Berhenti: tekan lama tombol lensa."
            textSize = 13f
            setPadding(0, 16.px(), 0, 0)
            gravity = Gravity.START
        })
        setContentView(ScrollView(this).apply { addView(root) })
        ensureOcrModel(prefs.getString("lang", "auto") ?: "auto")
        status.text = if (Settings.canDrawOverlays(this))
            "Izin tampil di atas aplikasi lain sudah aktif. Tinggal mulai."
        else "Mulai dari tombol 1."
    }
    private fun ensureOcrModel(lang: String) {
        OcrModels.ensureDownloaded(
            this, lang,
            onDownloading = {
                if (::status.isInitialized)
                    status.text = "Model OCR lagi diunduh, tunggu sebentar (butuh internet)."
            }
        )
    }
}
