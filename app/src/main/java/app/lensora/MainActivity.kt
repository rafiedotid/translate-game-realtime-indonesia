package app.lensora

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup

/**
 * Layar utama clean Material 3: header, kartu status + Mulai/OFF,
 * mode, bahasa sumber → tujuan (daftar cari), mesin, izin yang belum
 * beres saja. Teks pendek, aksen ungu #6879ef hemat, gelap/terang ikut
 * sistem (Theme.Material3.DayNight).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var runStatus: TextView
    private lateinit var permBtn: MaterialButton
    private lateinit var startBtn: MaterialButton
    private lateinit var offBtn: MaterialButton
    private lateinit var srcBtn: MaterialButton
    private lateinit var dstBtn: MaterialButton

    private val prefs by lazy { getSharedPreferences("prefs", Context.MODE_PRIVATE) }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, OverlayService::class.java).apply {
                putExtra("resultCode", result.resultCode)
                putExtra("data", result.data)
                putExtra("lang", prefs.getString("lang", "auto"))
                putExtra("mode", prefs.getString("mode", "click"))
                putExtra("target", prefs.getString("target", "id"))
                putExtra("engine", prefs.getString("engine", "mlkit"))
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent)
            else startService(intent)
            status.text = "Jalan. Buka game/manga/web-nya."
            refreshUi()
            moveTaskToBack(true)
        } else {
            status.text = "Izin rekam layar ditolak."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Izin notifikasi sengaja tidak diminta: tetap jalan walau
        // notifikasi dimatikan user.
        val dp = resources.displayMetrics.density
        fun Int.px() = (this * dp).toInt()
        fun label(text: String) = TextView(this).apply {
            this.text = text; textSize = 14f
            setPadding(0, 18.px(), 0, 6.px())
        }
        fun card(content: LinearLayout) = MaterialCardView(this).apply {
            radius = 20.px().toFloat()
            cardElevation = 0f
            strokeWidth = 1.px()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16.px() }
            addView(content.apply { setPadding(20.px(), 16.px(), 20.px(), 20.px()) })
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.px(), 36.px(), 24.px(), 28.px())
        }
        // Header
        root.addView(TextView(this).apply {
            text = "Lensora"; textSize = 32f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Translate layar langsung di tempatnya."
            textSize = 15f; setPadding(0, 4.px(), 0, 4.px())
        })

        // Kartu status + Mulai/OFF
        val statusCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        runStatus = TextView(this).apply {
            text = "● Berhenti"; textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        statusCard.addView(runStatus)
        status = TextView(this).apply {
            textSize = 14f; setPadding(0, 6.px(), 0, 14.px())
        }
        statusCard.addView(status)
        permBtn = MaterialButton(this).apply {
            text = "Izinkan tampil di atas aplikasi lain"
            minHeight = 56.px()
            setOnClickListener {
                val mode = prefs.getString("mode", "click") ?: "click"
                if (mode == "click" && Build.VERSION.SDK_INT >= 30) {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } else {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        }
        statusCard.addView(permBtn)
        startBtn = MaterialButton(this).apply {
            text = "Mulai"; textSize = 18f; minHeight = 60.px()
            setOnClickListener {
                val mode = prefs.getString("mode", "click") ?: "click"
                if (mode == "click" && Build.VERSION.SDK_INT >= 30) {
                    // Jalur utama mode Klik: AccessibilityService, tanpa
                    // rekam layar dan tanpa notifikasi persisten.
                    if (!accessibilityEnabled()) {
                        status.text = "Aktifkan Lensora di Aksesibilitas, lalu kembali dan Mulai."
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        return@setOnClickListener
                    }
                    if (LensoraAccessibilityService.startFromApp()) {
                        status.text = "Jalan. Buka game/manga/web-nya, ketuk tombol lensa."
                        refreshUi()
                        moveTaskToBack(true)
                    } else {
                        status.text = "Layanan aksesibilitas belum siap, tunggu sebentar lalu Mulai lagi."
                    }
                    return@setOnClickListener
                }
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    status.text = "Izinkan dulu tampil di atas aplikasi lain."
                    refreshUi()
                    return@setOnClickListener
                }
                val mpm = getSystemService(MediaProjectionManager::class.java)
                projectionLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }
        statusCard.addView(startBtn)
        offBtn = MaterialButton(this).apply {
            text = "OFF — Berhenti"; textSize = 20f; minHeight = 64.px()
            setBackgroundColor(android.graphics.Color.parseColor("#D93025"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10.px() }
            setOnClickListener {
                LensoraAccessibilityService.stopFromApp()
                stopService(Intent(this@MainActivity, OverlayService::class.java))
                status.text = "Berhenti."
                Toast.makeText(this@MainActivity, "Translate berhenti", Toast.LENGTH_SHORT).show()
                refreshUi()
            }
        }
        statusCard.addView(offBtn)
        root.addView(card(statusCard))

        // Pilihan
        val optCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        optCard.addView(label("Mode").apply { setPadding(0, 0, 0, 6.px()) })
        optCard.addView(chipGroup(
            "mode", "click",
            listOf("click" to "Klik sekali", "realtime" to "Real time")
        ))
        optCard.addView(label("Bahasa"))
        val langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        srcBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { pickLanguage(source = true) }
        }
        langRow.addView(srcBtn)
        langRow.addView(TextView(this).apply {
            text = "  →  "; textSize = 18f
            gravity = android.view.Gravity.CENTER_VERTICAL
        })
        dstBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { pickLanguage(source = false) }
        }
        langRow.addView(dstBtn)
        optCard.addView(langRow)
        optCard.addView(TextView(this).apply {
            text = "OCR membaca huruf Latin, Jepang, Korea, China. Huruf lain belum bisa."
            textSize = 12f; setPadding(0, 6.px(), 0, 0)
        })
        optCard.addView(label("Mesin translate"))
        optCard.addView(chipGroup(
            "engine", "mlkit",
            listOf(
                "mlkit" to "ML Kit · offline",
                "google" to "Google · online",
                "mymemory" to "MyMemory · online",
                "libre" to "LibreTranslate · online"
            )
        ))
        optCard.addView(TextView(this).apply {
            text = "Mesin online tidak mengunduh model. Model hanya diunduh bila memilih ML Kit."
            textSize = 12f; setPadding(0, 6.px(), 0, 0)
        })
        root.addView(card(optCard))

        root.addView(TextView(this).apply {
            text = "Mode Klik tanpa notifikasi persisten. Berhenti: tombol OFF " +
                "atau tekan lama tombol lensa. Tombol diam 3 detik separuh sembunyi di tepi."
            textSize = 13f; setPadding(0, 20.px(), 0, 0)
        })
        setContentView(ScrollView(this).apply { addView(root) })
        ensureOcrModel(prefs.getString("lang", "auto") ?: "auto")
        status.text = if (Settings.canDrawOverlays(this)) "Siap mulai."
            else "Izinkan dulu, lalu Mulai."
        refreshUi()
    }

    private fun chipGroup(
        key: String, default: String, options: List<Pair<String, String>>
    ): ChipGroup {
        val group = ChipGroup(this).apply { isSingleSelection = true }
        for ((code, labelText) in options) {
            group.addView(Chip(this).apply {
                text = labelText; isCheckable = true
                isChecked = (prefs.getString(key, default) ?: default) == code
                setOnClickListener { prefs.edit().putString(key, code).apply(); refreshUi() }
            })
        }
        return group
    }

    /** Daftar bahasa lengkap dengan pencarian. */
    private fun pickLanguage(source: Boolean) {
        val items = if (source) listOf("auto" to "Otomatis") + Languages.all
            else Languages.all
        val search = EditText(this).apply { hint = "Cari bahasa…" }
        val list = ListView(this)
        var shown = items
        val adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_1, shown.map { it.second }
        )
        list.adapter = adapter
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(search); addView(list)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (source) "Bahasa sumber" else "Translate ke")
            .setView(box)
            .setNegativeButton("Batal", null)
            .create()
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase() ?: ""
                shown = if (q.isEmpty()) items
                    else items.filter { it.second.lowercase().contains(q) }
                adapter.clear(); adapter.addAll(shown.map { it.second })
                adapter.notifyDataSetChanged()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        list.setOnItemClickListener { _, _, pos, _ ->
            val code = shown[pos].first
            if (source) {
                prefs.edit().putString("lang", code).apply()
                ensureOcrModel(code)
            } else prefs.edit().putString("target", code).apply()
            refreshUi()
            dialog.dismiss()
        }
        dialog.show()
    }

    /** Status Jalan/Berhenti, OFF selalu kelihatan saat jalan, izin yang
     *  sudah beres disembunyikan. Dicek tiap aplikasi dibuka/difokuskan. */
    private fun refreshUi() {
        if (!::runStatus.isInitialized) return
        val running = OverlayService.isRunning || LensoraAccessibilityService.isRunning
        runStatus.text = if (running) "● Jalan" else "● Berhenti"
        runStatus.setTextColor(
            android.graphics.Color.parseColor(if (running) "#188038" else "#80868B")
        )
        offBtn.visibility = if (running) View.VISIBLE else View.GONE
        startBtn.visibility = if (running) View.GONE else View.VISIBLE
        val mode = prefs.getString("mode", "click") ?: "click"
        if (mode == "click" && Build.VERSION.SDK_INT >= 30) {
            permBtn.text = "Aktifkan Lensora di Aksesibilitas"
            permBtn.visibility = if (accessibilityEnabled()) View.GONE else View.VISIBLE
        } else {
            permBtn.text = "Izinkan tampil di atas aplikasi lain"
            permBtn.visibility =
                if (Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
        }
        srcBtn.text = Languages.label(prefs.getString("lang", "auto") ?: "auto")
        dstBtn.text = Languages.label(prefs.getString("target", "id") ?: "id")
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun accessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any {
            it.equals("$packageName/${LensoraAccessibilityService::class.java.name}", true) ||
                it.equals("$packageName/.LensoraAccessibilityService", true)
        }
    }

    private fun ensureOcrModel(lang: String) {
        OcrModels.ensureDownloaded(
            this, lang,
            onDownloading = {
                if (::status.isInitialized)
                    status.text = "Model OCR lagi diunduh, tunggu sebentar."
            }
        )
    }
}
