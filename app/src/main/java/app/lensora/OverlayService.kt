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

    private lateinit var wm: WindowManager
    private var button: TextView? = null
    private var overlay: TranslateOverlayView? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var lang = "auto"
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
        if (intent == null || projection != null) return START_NOT_STICKY
        lang = intent.getStringExtra("lang") ?: "auto"
        val resultCode = intent.getIntExtra("resultCode", 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra("data", Intent::class.java)
        else intent.getParcelableExtra("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        startForegroundCompat()
        wm = getSystemService(WindowManager::class.java)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(metrics)
        screenW = metrics.widthPixels; screenH = metrics.heightPixels
        val scale = minOf(1f, 1080f / screenW)
        capW = (screenW * scale).toInt(); capH = (screenH * scale).toInt()

        thread = HandlerThread("capture").apply { start() }
        bg = Handler(thread.looper)

        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, bg)
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection?.createVirtualDisplay(
            "translate", capW, capH, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, bg
        )
        showOverlay()
        showButton()
        warmUpModels()
        schedule()
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("translate", "Lensora", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notif: Notification = Notification.Builder(this, "translate")
            .setContentTitle("Lensora berjalan")
            .setContentText("Teks layar diterjemahkan ke Bahasa Indonesia")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(1, notif)
    }

    private fun overlayParams(w: Int, h: Int, touchable: Boolean): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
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
        val size = (56 * density).toInt()
        val btn = TextView(this).apply {
            text = "ID"
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#6879EF"))
            }
            elevation = 8f * density
        }
        val p = overlayParams(size, size, touchable = true)
        p.gravity = Gravity.TOP or Gravity.START
        p.x = screenW - size - (12 * density).toInt()
        p.y = (120 * density).toInt()
        buttonRect = RectF(p.x.toFloat(), p.y.toFloat(), (p.x + size).toFloat(), (p.y + size).toFloat())
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        var downAt = 0L
        btn.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y
                    moved = false; downAt = System.currentTimeMillis(); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt(); val dy = (e.rawY - downY).toInt()
                    if (abs(dx) + abs(dy) > 12 * density) moved = true
                    p.x = (startX + dx).coerceIn(0, screenW - size)
                    p.y = (startY + dy).coerceIn(0, screenH - size)
                    wm.updateViewLayout(btn, p)
                    buttonRect = RectF(p.x.toFloat(), p.y.toFloat(), (p.x + size).toFloat(), (p.y + size).toFloat())
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (System.currentTimeMillis() - downAt > 600) {
                            Toast.makeText(this, "Translate berhenti", Toast.LENGTH_SHORT).show()
                            stopSelf()
                        } else {
                            paused = !paused
                            btn.alpha = if (paused) 0.45f else 1f
                            if (paused) { overlay?.boxes = emptyList(); overlay?.invalidate() }
                            else lastHash = 0
                            Toast.makeText(
                                this, if (paused) "Jeda" else "Lanjut", Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    true
                }
                else -> false
            }
        }
        button = btn
        wm.addView(btn, p)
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
            kana -> "ja"; hangul -> "ko"; han -> "zh"; else -> "en"
        }
    }

    private fun translatorFor(code: String): Translator =
        translators.getOrPut(code) {
            val src = when (code) {
                "ja" -> TranslateLanguage.JAPANESE
                "ko" -> TranslateLanguage.KOREAN
                "zh" -> TranslateLanguage.CHINESE
                else -> TranslateLanguage.ENGLISH
            }
            val t = Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(src)
                    .setTargetLanguage(TranslateLanguage.INDONESIAN)
                    .build()
            )
            t.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener { ready.add(code) }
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

    private fun warmUpModels() {
        val codes = if (lang == "auto") listOf("en", "ja") else listOf(lang)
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
                if (!paused && !busy) capture()
                bg.postDelayed(this, 500)
            }
        }, 500)
    }

    private fun capture() {
        val image = try { reader?.acquireLatestImage() } catch (e: Exception) { null } ?: return
        busy = true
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

    private fun hashOf(bitmap: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(bitmap, 32, 32, false)
        var h = 1125899906842597L
        for (y in 0 until 32) for (x in 0 until 32) {
            h = h * 31 + (small.getPixel(x, y) ushr 4)
        }
        small.recycle()
        return h
    }

    private fun process(bitmap: Bitmap) {
        val h = hashOf(bitmap)
        if (h == lastHash) return
        lastHash = h
        // Tutup area overlay sendiri supaya tidak ikut terbaca OCR.
        val canvas = Canvas(bitmap)
        val paint = android.graphics.Paint().apply { color = Color.BLACK }
        val sx = capW.toFloat() / screenW
        val sy = capH.toFloat() / screenH
        overlay?.boxes?.forEach { b ->
            canvas.drawRect(
                b.rect.left * sx, b.rect.top * sy, b.rect.right * sx, b.rect.bottom * sy, paint
            )
        }
        canvas.drawRect(
            buttonRect.left * sx, buttonRect.top * sy,
            buttonRect.right * sx, buttonRect.bottom * sy, paint
        )

        val input = InputImage.fromBitmap(bitmap, 0)
        data class Line(val text: String, val rect: RectF)
        val lines = mutableListOf<Line>()
        for (rec in recognizers()) {
            try {
                val result = Tasks.await(rec.process(input))
                for (block in result.textBlocks) for (line in block.lines) {
                    val box = line.boundingBox ?: continue
                    val text = line.text.trim()
                    if (text.length < 2) continue
                    if (text.none { it.isLetter() }) continue
                    val rect = RectF(
                        box.left / sx, box.top / sy, box.right / sx, box.bottom / sy
                    )
                    val dup = lines.any { old ->
                        RectF.intersects(old.rect, rect) &&
                            abs(old.rect.centerX() - rect.centerX()) < rect.width() / 2
                    }
                    if (!dup) lines.add(Line(text, rect))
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

        val boxes = mutableListOf<Box>()
        for (line in lines.take(40)) {
            val code = sourceLangOf(line.text)
            val key = "$code|${line.text}"
            var translated = cache[key]
            if (translated == null) {
                if (code !in ready) { translatorFor(code); continue }
                translated = try {
                    Tasks.await(translatorFor(code).translate(line.text))
                } catch (e: Exception) { null }
                if (translated.isNullOrBlank()) continue
                if (cache.size > 2000) cache.clear()
                cache[key] = translated
            }
            if (!translated.equals(line.text, ignoreCase = true)) {
                boxes.add(Box(line.rect, translated))
            }
        }
        val signature = boxes.joinToString("|") { "${it.rect}|${it.text}" }
        if (signature != lastShown) {
            lastShown = signature
            main.post {
                overlay?.boxes = boxes
                overlay?.invalidate()
            }
        }
    }

    override fun onDestroy() {
        running = false
        try { button?.let { wm.removeView(it) } } catch (_: Exception) {}
        try { overlay?.let { wm.removeView(it) } } catch (_: Exception) {}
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
