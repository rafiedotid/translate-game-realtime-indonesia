package app.lensora

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_STOP = "app.lensora.STOP"
        @Volatile var isRunning = false
    }

    private lateinit var wm: WindowManager
    private var button: android.widget.ImageView? = null
    private var overlay: TranslateOverlayView? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var lang = "auto"
    private var mode = "click"
    private var target = "id"
    private var engine = "mlkit"
    @Volatile private var running = true
    @Volatile private var paused = false
    @Volatile private var busy = false
    private var lastHash = 0L
    private var lastShown = ""
    private val cache = ConcurrentHashMap<String, String>()
    private val translators = ConcurrentHashMap<String, Translator>()
    private val ready = ConcurrentHashMap.newKeySet<String>()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var thread: HandlerThread
    private lateinit var bg: Handler
    private var screenW = 0
    private var screenH = 0
    private var capW = 0
    private var capH = 0
    private var buttonRect = RectF()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopCleanly(); return START_NOT_STICKY }
        if (intent == null || projection != null) return START_NOT_STICKY
        lang = intent.getStringExtra("lang") ?: "auto"
        mode = intent.getStringExtra("mode") ?: "click"
        target = intent.getStringExtra("target") ?: "id"
        engine = intent.getStringExtra("engine") ?: "mlkit"
        val resultCode = intent.getIntExtra("resultCode", 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra("data", Intent::class.java)
        else intent.getParcelableExtra("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        isRunning = true
        startForegroundCompat()
        wm = getSystemService(WindowManager::class.java)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(metrics)
        screenW = metrics.widthPixels; screenH = metrics.heightPixels
        val scale = minOf(1f, 1440f / screenW)
        capW = (screenW * scale).toInt(); capH = (screenH * scale).toInt()

        thread = HandlerThread("capture").apply { start() }
        bg = Handler(thread.looper)

        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { if (running) stopCleanly() }
        }, bg)
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection?.createVirtualDisplay(
            "translate", capW, capH, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, bg
        )
        showOverlay()
        showButton()
        warmUpModels()
        if (mode == "click") {
            main.post {
                Toast.makeText(
                    this, "Mode Klik: ketuk tombol ID buat translate",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else schedule()
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("translate", "Lensora", NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        // Silent/minimal dan BISA digeser/dihapus user tanpa menghentikan
        // service (setOngoing false; Android 14+ notifikasi foreground
        // service memang dismissible). Tombol Berhenti tetap ada.
        val notif: Notification = Notification.Builder(this, "translate")
            .setContentTitle("Lensora berjalan")
            .setContentText("Ketuk untuk buka aplikasi")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Berhenti", stop).build())
            .setOngoing(false)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(1, notif)
    }

    private fun overlayParams(w: Int, h: Int, touchable: Boolean): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        // TANPA FLAG_SECURE: user harus bisa screenshot layarnya.
        // Anti OCR-sendiri cukup dengan menyembunyikan overlay sesaat
        // sebelum tangkap frame (lihat captureCycle).
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(w, h, type, flags, PixelFormat.TRANSLUCENT)
    }

    private fun showOverlay() {
        overlay = TranslateOverlayView(this)
        val p = overlayParams(screenW, screenH, touchable = false)
        p.gravity = Gravity.TOP or Gravity.START
        wm.addView(overlay, p)
    }

    private fun showButton() {
        val density = resources.displayMetrics.density
        val size = (48 * density).toInt()
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#6879EF"))
            setStroke((1.5f * density).toInt(), Color.argb(90, 255, 255, 255))
        }
        val btn = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_lens)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            val pad = (11 * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = circle
            elevation = 6f * density
            alpha = 0.9f
            contentDescription = "Lensora"
        }
        val p = overlayParams(size, size, touchable = true)
        p.gravity = Gravity.TOP or Gravity.START
        // Posisi tombol diingat; bawaan nempel tepi kanan.
        val saved = getSharedPreferences("prefs", MODE_PRIVATE)
        p.x = if (saved.getBoolean("btnLeft", false)) 0 else screenW - size
        p.y = saved.getInt("btnY", (140 * density).toInt())
            .coerceIn(0, screenH - size)
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        var downAt = 0L
        // Diam ~3 detik: tombol geser nempel tepi, separuh tersembunyi
        // + transparan biar tidak mengganggu. Separuhnya tetap bisa
        // diketuk; disentuh/digeser langsung balik penuh.
        var halfHidden = false
        val dim = Runnable {
            btn.alpha = if (paused) 0.35f else 0.45f
            halfHidden = true
            p.x = if (p.x + size / 2 < screenW / 2) -size / 2 else screenW - size / 2
            try { wm.updateViewLayout(btn, p) } catch (_: Exception) {}
        }
        fun wake() {
            btn.alpha = if (paused) 0.55f else 0.95f
            if (halfHidden) {
                halfHidden = false
                p.x = if (p.x < screenW / 2) 0 else screenW - size
                try { wm.updateViewLayout(btn, p) } catch (_: Exception) {}
            }
            main.removeCallbacks(dim)
            main.postDelayed(dim, 3000)
        }
        // Tekan lama 600ms langsung berhenti, tidak menunggu jari diangkat
        // (cara lama gagal bila jari bergeser sedikit = dianggap geser).
        var longPressFired = false
        val longPress = Runnable {
            longPressFired = true
            Toast.makeText(this, "Translate berhenti", Toast.LENGTH_SHORT).show()
            stopCleanly()
        }
        btn.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    wake()
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y
                    moved = false; downAt = System.currentTimeMillis()
                    longPressFired = false
                    main.postDelayed(longPress, 600)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt(); val dy = (e.rawY - downY).toInt()
                    if (abs(dx) + abs(dy) > 10 * density) {
                        moved = true
                        main.removeCallbacks(longPress)
                    }
                    p.x = (startX + dx).coerceIn(0, screenW - size)
                    p.y = (startY + dy).coerceIn(0, screenH - size)
                    wm.updateViewLayout(btn, p)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress)
                    if (longPressFired) return@setOnTouchListener true
                    // Seret ke bawah layar = berhenti (logika bubble
                    // Google Tap to Translate: drag ke X di bawah).
                    if (moved && e.rawY > screenH - 90 * density) {
                        Toast.makeText(this, "Translate berhenti", Toast.LENGTH_SHORT).show()
                        stopCleanly()
                        return@setOnTouchListener true
                    }
                    // Lepas geser: nempel ke tepi terdekat, posisi diingat.
                    p.x = if (p.x + size / 2 < screenW / 2) 0 else screenW - size
                    wm.updateViewLayout(btn, p)
                    getSharedPreferences("prefs", MODE_PRIVATE).edit()
                        .putBoolean("btnLeft", p.x == 0).putInt("btnY", p.y).apply()
                    if (!moved) {
                        if (mode == "click") {
                            if (!busy) {
                                lastHash = 0
                                forceNextApply = true
                                bg.post { captureCycle() }
                            }
                        } else {
                            paused = !paused
                            // Status jelas: jeda = ikon pause + abu-abu.
                            btn.setImageResource(
                                if (paused) R.drawable.ic_pause else R.drawable.ic_lens
                            )
                            circle.setColor(
                                Color.parseColor(if (paused) "#8A8FA3" else "#6879EF")
                            )
                            if (paused) { overlay?.boxes = emptyList(); overlay?.invalidate(); lastBoxes = emptyList(); lastShown = "" }
                            else lastHash = 0
                            Toast.makeText(
                                this, if (paused) "Jeda" else "Lanjut", Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    wake()
                    true
                }
                else -> false
            }
        }
        button = btn
        wm.addView(btn, p)
        wake()
    }

    private var recognizerList: List<TextRecognizer>? = null
    private var ocrToastAt = 0L

    private fun recognizers(): List<TextRecognizer> =
        recognizerList ?: OcrModels.recognizersFor(lang).also { recognizerList = it }

    private fun sourceLangOf(text: String): String {
        if (lang != "auto") return lang
        var kana = false; var hangul = false; var han = false
        for (c in text) {
            when (c.code) {
                in 0x3040..0x30FF -> kana = true
                in 0xAC00..0xD7AF -> hangul = true
                in 0x4E00..0x9FFF -> han = true
            }
        }
        return when {
            kana -> "ja"; hangul -> "ko"; han -> "zh-CN"; else -> "en"
        }
    }

    /** Translator ML Kit; null bila bahasa di luar subset ML Kit. */
    private fun translatorFor(code: String): Translator? {
        val srcCode = Languages.mlKitCode(code) ?: return null
        val dstCode = Languages.mlKitCode(target) ?: return null
        val key = "$srcCode>$dstCode"
        return translators.getOrPut(key) {
            val t = Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(srcCode)
                    .setTargetLanguage(dstCode)
                    .build()
            )
            t.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener { ready.add(key) }
                .addOnFailureListener {
                    main.post {
                        Toast.makeText(
                            this, "Model bahasa gagal diunduh, cek internet",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            t
        }
    }

    private fun warmUpModels() {
        val codes = if (lang == "auto") listOf("en", "ja") else listOf(lang)
        if (engine != "mlkit" && Languages.mlKitCode(target) == null) { /* online saja */ }
        codes.forEach { translatorFor(it) }
        OcrModels.ensureDownloaded(
            this, lang,
            onDownloading = {
                main.post {
                    Toast.makeText(
                        this, "Model OCR lagi diunduh, tunggu sebentar",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
    }

    private fun schedule() {
        bg.postDelayed(object : Runnable {
            override fun run() {
                if (!running) return
                if (!paused && !busy) captureCycle()
                bg.postDelayed(this, 500)
            }
        }, 500)
    }

    /**
     * Sembunyikan SEMUA overlay (tombol + kotak terjemahan) sesaat sebelum
     * frame diambil, tampilkan lagi begitu frame di tangan. Tanpa ini OCR
     * membaca teks terjemahan sendiri dan hasilnya gibberish + berosilasi.
     */
    private fun captureCycle() {
        busy = true
        // Buang frame lama yang masih antre supaya yang diambil berikutnya
        // pasti frame sesudah overlay disembunyikan.
        try { reader?.acquireLatestImage()?.close() } catch (_: Exception) {}
        main.post {
            overlay?.visibility = android.view.View.INVISIBLE
            button?.visibility = android.view.View.INVISIBLE
        }
        // Beri waktu kompositor menggambar layar tanpa overlay, lalu ambil
        // frame terbaru; ulangi sebentar bila frame belum datang.
        var tries = 0
        fun attempt() {
            val image = try { reader?.acquireLatestImage() } catch (_: Exception) { null }
            if (image == null) {
                if (++tries <= 5 && running) bg.postDelayed({ attempt() }, 60)
                else { restoreOverlay(); busy = false }
                return
            }
            restoreOverlay()
            worker.execute {
                try {
                    val plane = image.planes[0]
                    val rowStride = plane.rowStride
                    val pixelStride = plane.pixelStride
                    val padded = Bitmap.createBitmap(
                        rowStride / pixelStride, capH, Bitmap.Config.ARGB_8888
                    )
                    padded.copyPixelsFromBuffer(plane.buffer)
                    image.close()
                    val bitmap = Bitmap.createBitmap(padded, 0, 0, capW, capH)
                    padded.recycle()
                    process(bitmap)
                    bitmap.recycle()
                } catch (e: Exception) {
                    try { image.close() } catch (_: Exception) {}
                } finally {
                    busy = false
                }
            }
        }
        bg.postDelayed({ attempt() }, 90)
    }

    private fun restoreOverlay() {
        main.post {
            if (!paused) overlay?.visibility = android.view.View.VISIBLE
            button?.visibility = android.view.View.VISIBLE
        }
    }

    private fun hashOf(bitmap: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(bitmap, 32, 32, false)
        var h = 1125899906842597L
        for (y in 0 until 32) for (x in 0 until 32) {
            h = h * 31 + (small.getPixel(x, y) ushr 4)
        }
        small.recycle()
        return h
    }

    private data class Block(val text: String, val rect: RectF, val conf: Float, val lineH: Float, val lines: Int)

    private var candidateSig = ""
    private var candidateSince = 0L
    private var emptyStreak = 0
    @Volatile private var forceNextApply = false
    private var lastBoxes: List<Box> = emptyList()

    private val indoWords = setOf(
        "yang", "dan", "tidak", "dari", "untuk", "dengan", "adalah", "ini",
        "itu", "atau", "pada", "dalam", "juga", "akan", "sudah", "bisa",
        "ada", "ke", "di", "sebagai", "oleh", "lebih", "saat", "telah"
    )

    /** Buang OCR sampah: terlalu pendek, bukan huruf, mirip Bahasa
     *  Indonesia (overlay sendiri), nama brand CamelCase, gibberish. */
    private fun looksValid(text: String): Boolean {
        val t = text.trim()
        if (t.length < 3) return false
        val letters = t.count { it.isLetter() }
        if (letters < 3 || letters.toFloat() / t.length < 0.55f) return false
        val words = t.lowercase().split(Regex("[^a-z\u00C0-\u024F]+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        // Teks yang sudah Bahasa Indonesia tidak perlu diterjemahkan;
        // ini juga menyaring sisa overlay sendiri bila ada yang lolos.
        if (target == "id" && sourceLangOf(t) == "en" && words.count { it in indoWords } >= 2) return false
        // Satu kata CamelCase = nama brand/judul, terjemahannya ngawur.
        if (!t.contains(' ') && t.drop(1).any { it.isUpperCase() }) return false
        // Gibberish: kata panjang tanpa vokal masuk akal.
        val longWords = words.filter { it.length >= 6 }
        if (longWords.isNotEmpty() && longWords.all { w -> w.none { it in "aiueo" } }) return false
        if (words.any { it.length > 22 }) return false
        return true
    }

    private fun iou(a: RectF, b: RectF): Float {
        val x = maxOf(0f, minOf(a.right, b.right) - maxOf(a.left, b.left))
        val y = maxOf(0f, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))
        val inter = x * y
        if (inter <= 0f) return 0f
        val union = a.width() * a.height() + b.width() * b.height() - inter
        return if (union > 0f) inter / union else 0f
    }

    private fun webCode(code: String) = Languages.onlineCode(engine, code)

    private fun httpGet(url: String): String? = try {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 4000; conn.readTimeout = 4000
        conn.setRequestProperty("User-Agent", "Lensora/1.3")
        if (conn.responseCode !in 200..299) null
        else conn.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Exception) { null }

    private fun httpPostJson(url: String, json: String): String? = try {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 4000; conn.readTimeout = 4000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("User-Agent", "Lensora/1.3")
        conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode !in 200..299) null
        else conn.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Exception) { null }

    /** Mesin online pilihan user; gagal/limit -> fallback ML Kit offline. */
    private fun translateOnline(code: String, text: String): String? {
        val q = java.net.URLEncoder.encode(text, "UTF-8")
        return when (engine) {
            "google" -> {
                val body = httpGet(
                    "https://translate.googleapis.com/translate_a/single" +
                        "?client=gtx&sl=${webCode(code)}&tl=${webCode(target)}&dt=t&q=$q"
                ) ?: return null
                try {
                    val segments = org.json.JSONArray(body).getJSONArray(0)
                    buildString {
                        for (i in 0 until segments.length()) {
                            append(segments.getJSONArray(i).optString(0))
                        }
                    }.ifBlank { null }
                } catch (_: Exception) { null }
            }
            "mymemory" -> {
                val body = httpGet(
                    "https://api.mymemory.translated.net/get?q=$q" +
                        "&langpair=${webCode(code)}|${webCode(target)}"
                ) ?: return null
                try {
                    val obj = org.json.JSONObject(body)
                    if (obj.optString("responseStatus") != "200") null
                    else obj.getJSONObject("responseData")
                        .optString("translatedText").ifBlank { null }
                } catch (_: Exception) { null }
            }
            "libre" -> {
                val payload = org.json.JSONObject()
                    .put("q", text).put("source", webCode(code))
                    .put("target", webCode(target)).put("format", "text").toString()
                // Endpoint publik bisa menolak tanpa API key -> null,
                // lalu fallback ML Kit (sudah ditulis jujur di UI).
                val body = httpPostJson("https://libretranslate.com/translate", payload)
                    ?: return null
                try {
                    org.json.JSONObject(body).optString("translatedText").ifBlank { null }
                } catch (_: Exception) { null }
            }
            else -> null
        }
    }

    private fun translateText(code: String, text: String): String? {
        if (engine != "mlkit") {
            translateOnline(code, text)?.let { return it }
        }
        val translator = translatorFor(code) ?: run {
            // Bahasa di luar subset ML Kit: jujur, sarankan mesin online.
            val now = System.currentTimeMillis()
            if (now - ocrToastAt > 15000) {
                ocrToastAt = now
                main.post {
                    Toast.makeText(
                        this,
                        "Bahasa ini tidak didukung ML Kit offline, pilih mesin Google",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            return null
        }
        val key = "${Languages.mlKitCode(code)}>${Languages.mlKitCode(target)}"
        if (key !in ready) return null
        return try {
            Tasks.await(translator.translate(text))
        } catch (_: Exception) { null }
    }


    private fun normalize(t: String) =
        t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** Nama aplikasi/brand dibiarkan asli, tidak diterjemahkan. */
    private val brandNames = setOf(
        "tiktok", "instagram", "facebook", "whatsapp", "whatsapp business",
        "telegram", "discord", "threads", "messenger", "x", "twitter",
        "youtube", "google", "chrome", "gmail", "spotify", "netflix",
        "shopee", "tokopedia", "lazada", "gojek", "grab", "dana", "ovo",
        "gopay", "shopeepay", "lensora", "miui", "hyperos", "poco",
        "samsung", "xiaomi", "oppo", "vivo", "realme", "iphone", "android",
        "windows", "microsoft", "apple", "amazon", "twitch", "reddit",
        "pinterest", "snapchat", "linkedin", "zoom", "capcut", "canva"
    )

    private fun isBrandName(text: String): Boolean {
        val n = normalize(text)
        if (n in brandNames) return true
        // Semua kata nama brand (mis. "TikTok Instagram") juga dilewati.
        val words = n.split(' ').filter { it.isNotEmpty() }
        return words.isNotEmpty() && words.all { it in brandNames }
    }

    /**
     * Warna latar dominan di dalam + cincin sekitar bounding box teks
     * asli, supaya kotak terjemahan menyatu dengan latar (tanpa kotak
     * gelap). Warna teks: warna asli teks bila kontrasnya cukup, kalau
     * tidak putih di latar gelap / hitam di latar terang.
     */
    private fun sampleColors(bitmap: Bitmap, rect: RectF, sx: Float, sy: Float): Pair<Int, Int> {
        val l = (rect.left * sx).toInt(); val t = (rect.top * sy).toInt()
        val r = (rect.right * sx).toInt(); val b = (rect.bottom * sy).toInt()
        val counts = HashMap<Int, Int>()
        val sums = HashMap<Int, LongArray>()
        fun add(x: Int, y: Int) {
            if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) return
            val c = bitmap.getPixel(x, y)
            val key = ((Color.red(c) shr 5) shl 6) or ((Color.green(c) shr 5) shl 3) or
                (Color.blue(c) shr 5)
            counts[key] = (counts[key] ?: 0) + 1
            val a = sums.getOrPut(key) { LongArray(3) }
            a.set(0, a.get(0) + Color.red(c)); a.set(1, a.get(1) + Color.green(c)); a.set(2, a.get(2) + Color.blue(c))
        }
        // Di dalam kotak: latar biasanya mayoritas piksel.
        var y = t
        while (y < b) { var x = l; while (x < r) { add(x, y); x += 3 }; y += 3 }
        // Cincin di luar kotak: latar murni tanpa teks.
        val ring = maxOf(3, (rect.height() * sy * 0.35f).toInt())
        var x = l - ring
        while (x < r + ring) { add(x, t - ring / 2); add(x, b + ring / 2); x += 3 }
        y = t - ring
        while (y < b + ring) { add(l - ring / 2, y); add(r + ring / 2, y); y += 3 }
        val best = counts.maxByOrNull { it.value }?.key
            ?: return Color.rgb(16, 16, 24) to Color.WHITE
        val a = sums[best]!!; val n = counts[best]!!.toLong()
        val bg = Color.rgb((a[0] / n).toInt(), (a[1] / n).toInt(), (a[2] / n).toInt())
        // Warna teks asli: rata-rata piksel yang jauh dari warna latar.
        var tr = 0L; var tg = 0L; var tb = 0L; var tn = 0L
        y = t
        while (y < b) {
            var xx = l
            while (xx < r) {
                if (xx in 0 until bitmap.width && y in 0 until bitmap.height) {
                    val c = bitmap.getPixel(xx, y)
                    val dist = kotlin.math.abs(Color.red(c) - Color.red(bg)) +
                        kotlin.math.abs(Color.green(c) - Color.green(bg)) +
                        kotlin.math.abs(Color.blue(c) - Color.blue(bg))
                    if (dist > 240) { tr += Color.red(c); tg += Color.green(c); tb += Color.blue(c); tn++ }
                }
                xx += 2
            }
            y += 2
        }
        fun lum(c: Int) = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
        val fg = if (tn >= 8) {
            val orig = Color.rgb((tr / tn).toInt(), (tg / tn).toInt(), (tb / tn).toInt())
            if (kotlin.math.abs(lum(orig) - lum(bg)) >= 70) orig
            else if (lum(bg) < 140) Color.WHITE else Color.BLACK
        } else if (lum(bg) < 140) Color.WHITE else Color.BLACK
        return bg to fg
    }

    private fun process(bitmap: Bitmap) {
        val h = hashOf(bitmap)
        if (h == lastHash) return
        lastHash = h
        val sx = capW.toFloat() / screenW
        val sy = capH.toFloat() / screenH
        val input = InputImage.fromBitmap(bitmap, 0)
        val blocks = mutableListOf<Block>()
        for (rec in recognizers()) {
            try {
                val result = Tasks.await(rec.process(input))
                for (block in result.textBlocks) {
                    // Gabung baris satu blok yang berdekatan jadi satu
                    // terjemahan; pisah bila jarak antarbaris jauh.
                    var groupText = StringBuilder()
                    var groupRect: RectF? = null
                    var groupConf = 0f; var groupLines = 0; var groupLineH = 0f
                    fun flush() {
                        val r = groupRect ?: return
                        val text = groupText.toString().trim()
                        if (looksValid(text)) {
                            blocks.add(Block(text, RectF(r), groupConf / maxOf(1, groupLines), groupLineH / maxOf(1, groupLines), groupLines))
                        }
                        groupText = StringBuilder(); groupRect = null
                        groupConf = 0f; groupLines = 0; groupLineH = 0f
                    }
                    for (line in block.lines) {
                        val box = line.boundingBox ?: continue
                        val confs = line.elements.mapNotNull {
                            try { it.confidence } catch (_: Exception) { null }
                        }
                        val conf = if (confs.isEmpty()) 1f else confs.average().toFloat()
                        if (conf < 0.45f) continue
                        val rect = RectF(
                            box.left / sx, box.top / sy, box.right / sx, box.bottom / sy
                        )
                        val prev = groupRect
                        if (prev != null &&
                            (rect.top - prev.bottom > rect.height() * 1.6f ||
                                rect.left > prev.right + rect.height())
                        ) flush()
                        if (groupText.isNotEmpty()) groupText.append(' ')
                        groupText.append(line.text.trim())
                        groupRect = if (groupRect == null) RectF(rect)
                            else RectF(groupRect).apply { union(rect) }
                        groupConf += conf; groupLines++; groupLineH += rect.height()
                    }
                    flush()
                }
            } catch (_: Exception) {
                // Model OCR unbundled belum selesai diunduh.
                val now = System.currentTimeMillis()
                if (now - ocrToastAt > 15000) {
                    ocrToastAt = now
                    main.post {
                        Toast.makeText(
                            this, "Model OCR lagi diunduh, tunggu sebentar",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                OcrModels.ensureDownloaded(this, lang)
            }
        }

        // Dedupe kotak tumpang tindih (IoU): simpan teks terpanjang.
        val deduped = mutableListOf<Block>()
        for (b in blocks.sortedByDescending { it.text.length }) {
            if (deduped.none { iou(it.rect, b.rect) > 0.4f }) deduped.add(b)
        }
        val chosen = deduped
            .sortedWith(compareBy({ it.rect.top }, { it.rect.left }))
            .take(30)

        val boxes = mutableListOf<Box>()
        for (block in chosen) {
            if (isBrandName(block.text)) continue
            val code = sourceLangOf(block.text)
            if (code == target) continue
            val key = "$engine|$code>$target|${block.text}"
            var translated = cache[key]
            if (translated == null) {
                translated = translateText(code, block.text)
                if (translated.isNullOrBlank()) continue
                if (cache.size > 2000) cache.clear()
                cache[key] = translated
            }
            if (normalize(translated) != normalize(block.text)) {
                val (bgColor, textColor) = sampleColors(bitmap, block.rect, sx, sy)
                // Label satu baris rata tengah; paragraf banyak baris
                // rata kiri kecuali bloknya sempit di tengah layar.
                val center = block.lines == 1 ||
                    (block.rect.left > screenW * 0.15f && block.rect.right < screenW * 0.85f)
                boxes.add(Box(block.rect, translated, bgColor, textColor, block.lineH, center))
            }
        }
        applyStable(boxes)
    }

    /**
     * Anti berubah-ubah: hasil lama dipertahankan. Tampilan hanya diganti
     * bila hasil baru yang sama persis terlihat 2 frame berturut-turut.
     * Kotak dengan teks sama di posisi mirip memakai rect lama persis
     * (cache teks+posisi) supaya tidak geser-geser. Hasil kosong tidak
     * langsung menghapus tampilan; harus kosong 3 frame berturut-turut.
     * Mode Klik memaksa hasil tangkapan sekali langsung tampil.
     */
    private fun applyStable(rawBoxes: List<Box>) {
        // Snap ke rect lama untuk teks sama di posisi mirip.
        val boxes = rawBoxes.map { b ->
            val old = lastBoxes.firstOrNull {
                it.text == b.text &&
                    kotlin.math.abs(it.rect.centerX() - b.rect.centerX()) < 48f &&
                    kotlin.math.abs(it.rect.centerY() - b.rect.centerY()) < 48f
            }
            if (old != null) b.copy(rect = RectF(old.rect)) else b
        }
        fun grid(v: Float) = (v / 8f).toInt()
        val sig = boxes.joinToString("|") {
            "${grid(it.rect.left)},${grid(it.rect.top)},${grid(it.rect.right)},${grid(it.rect.bottom)}:${it.text}"
        }
        if (sig == lastShown) { candidateSig = ""; emptyStreak = 0; return }
        if (boxes.isEmpty() && lastBoxes.isNotEmpty() && !forceNextApply) {
            if (++emptyStreak < 3) return
        } else emptyStreak = 0
        // OCR frame baru jauh lebih sedikit dari tampilan sekarang =
        // kemungkinan frame buruk (scroll/blur); pertahankan yang lama
        // kecuali hasil sedikit itu stabil 2 frame.
        if (!forceNextApply && sig != candidateSig) {
            candidateSig = sig
            candidateSince = System.currentTimeMillis()
            return
        }
        forceNextApply = false
        lastShown = sig
        lastBoxes = boxes
        candidateSig = ""
        main.post {
            if (!paused) {
                overlay?.boxes = boxes
                overlay?.invalidate()
            }
        }
    }

    private val stopping = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Berhenti total dan bersih: overlay + tombol dicabut, notifikasi
     * dihapus, MediaProjection dilepas, service dimatikan. Dipakai tekan
     * lama tombol, tombol Berhenti notifikasi, dan onDestroy.
     */
    private fun stopCleanly() {
        if (!stopping.compareAndSet(false, true)) { stopSelf(); return }
        running = false
        isRunning = false
        main.post {
            try { button?.let { wm.removeView(it) } } catch (_: Exception) {}
            try { overlay?.let { wm.removeView(it) } } catch (_: Exception) {}
            button = null; overlay = null
        }
        try {
            if (Build.VERSION.SDK_INT >= 24)
                stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        } catch (_: Exception) {}
        try {
            getSystemService(NotificationManager::class.java).cancel(1)
        } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { reader?.close() } catch (_: Exception) {}
        reader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        isRunning = false
        try { button?.let { wm.removeView(it) } } catch (_: Exception) {}
        try { overlay?.let { wm.removeView(it) } } catch (_: Exception) {}
        try {
            if (Build.VERSION.SDK_INT >= 24)
                stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        } catch (_: Exception) {}
        try {
            getSystemService(NotificationManager::class.java).cancel(1)
        } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        translators.values.forEach { it.close() }
        recognizerList?.forEach { it.close() }
        worker.shutdownNow()
        if (::thread.isInitialized) thread.quitSafely()
        super.onDestroy()
    }
}
