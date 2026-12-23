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
    @Volatile private var forceNextCapture = false
    private var translateEngine: TranslateEngine? = null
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
        translateEngine = TranslateEngine(this, lang, target, engine, screenW, screenH) { boxes ->
            if (!paused) { overlay?.boxes = boxes; overlay?.invalidate() }
        }
        translateEngine?.warmUpModels()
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
            .build().apply {
                // HyperOS: pastikan tidak ada flag penahan clear.
                flags = flags and Notification.FLAG_NO_CLEAR.inv() and
                    Notification.FLAG_ONGOING_EVENT.inv()
            }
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
                                forceNextCapture = true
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
                            if (paused) { overlay?.boxes = emptyList(); overlay?.invalidate(); translateEngine?.clear() }
                            else translateEngine?.clear()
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
                    translateEngine?.process(bitmap, forceNextCapture.also { forceNextCapture = false })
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
        translateEngine?.close()
        worker.shutdownNow()
        if (::thread.isInitialized) thread.quitSafely()
        super.onDestroy()
    }
}
