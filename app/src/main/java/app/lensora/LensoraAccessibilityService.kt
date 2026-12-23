package app.lensora

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageView
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Jalur utama mode Klik (Android 11+): tombol mengambang +
 * takeScreenshot dari AccessibilityService. Tanpa MediaProjection dan
 * tanpa foreground service, jadi tidak ada notifikasi persisten yang
 * ditahan HyperOS. Mode Real time tetap MediaProjection di
 * OverlayService.
 */
class LensoraAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: LensoraAccessibilityService? = null
        @Volatile var isRunning = false

        fun startFromApp(): Boolean {
            val svc = instance ?: return false
            svc.showButton()
            return true
        }

        fun stopFromApp() {
            instance?.stopOverlay()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var wm: WindowManager? = null
    private var button: ImageView? = null
    private var overlay: TranslateOverlayView? = null
    private var engine: TranslateEngine? = null
    @Volatile private var busy = false
    private var screenW = 0
    private var screenH = 0

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        stopOverlay()
        if (instance === this) instance = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun overlayParams(w: Int, h: Int, touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        // TYPE_ACCESSIBILITY_OVERLAY: tidak butuh izin tampil di atas
        // aplikasi lain dan tidak memicu notifikasi sistem overlay.
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags, PixelFormat.TRANSLUCENT
        )
    }

    fun showButton() {
        if (Build.VERSION.SDK_INT < 30) return
        stopOverlay()
        val prefs = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        val lang = prefs.getString("lang", "auto") ?: "auto"
        val target = prefs.getString("target", "id") ?: "id"
        val engineName = prefs.getString("engine", "mlkit") ?: "mlkit"
        wm = getSystemService(WindowManager::class.java)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION") wm!!.defaultDisplay.getRealMetrics(metrics)
        screenW = metrics.widthPixels; screenH = metrics.heightPixels

        overlay = TranslateOverlayView(this)
        val op = overlayParams(screenW, screenH, touchable = false)
        op.gravity = Gravity.TOP or Gravity.START
        wm!!.addView(overlay, op)

        engine = TranslateEngine(this, lang, target, engineName, screenW, screenH) { boxes ->
            overlay?.boxes = boxes
            overlay?.invalidate()
        }
        engine?.warmUpModels()

        val density = resources.displayMetrics.density
        val size = (48 * density).toInt()
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#6879EF"))
            setStroke((1.5f * density).toInt(), Color.argb(90, 255, 255, 255))
        }
        val btn = ImageView(this).apply {
            setImageResource(R.drawable.ic_lens)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = (11 * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = circle
            elevation = 6f * density
            alpha = 0.9f
            contentDescription = "Lensora"
        }
        val p = overlayParams(size, size, touchable = true)
        p.gravity = Gravity.TOP or Gravity.START
        p.x = if (prefs.getBoolean("btnLeft", false)) 0 else screenW - size
        p.y = prefs.getInt("btnY", (140 * density).toInt()).coerceIn(0, screenH - size)

        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false
        var halfHidden = false
        val dim = Runnable {
            btn.alpha = 0.45f
            halfHidden = true
            p.x = if (p.x + size / 2 < screenW / 2) -size / 2 else screenW - size / 2
            try { wm?.updateViewLayout(btn, p) } catch (_: Exception) {}
        }
        fun wake() {
            btn.alpha = 0.95f
            if (halfHidden) {
                halfHidden = false
                p.x = if (p.x < screenW / 2) 0 else screenW - size
                try { wm?.updateViewLayout(btn, p) } catch (_: Exception) {}
            }
            main.removeCallbacks(dim)
            main.postDelayed(dim, 3000)
        }
        var longPressFired = false
        val longPress = Runnable {
            longPressFired = true
            Toast.makeText(this, "Translate berhenti", Toast.LENGTH_SHORT).show()
            stopOverlay()
        }
        btn.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    wake()
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y
                    moved = false; longPressFired = false
                    main.postDelayed(longPress, 600)
                    true
                }
                MotionEvent.ACTION_CANCEL -> { main.removeCallbacks(longPress); true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt(); val dy = (e.rawY - downY).toInt()
                    if (abs(dx) + abs(dy) > 10 * density) {
                        moved = true
                        main.removeCallbacks(longPress)
                    }
                    p.x = (startX + dx).coerceIn(0, screenW - size)
                    p.y = (startY + dy).coerceIn(0, screenH - size)
                    try { wm?.updateViewLayout(btn, p) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress)
                    if (longPressFired) return@setOnTouchListener true
                    if (moved && e.rawY > screenH - 90 * density) {
                        Toast.makeText(this, "Translate berhenti", Toast.LENGTH_SHORT).show()
                        stopOverlay()
                        return@setOnTouchListener true
                    }
                    p.x = if (p.x + size / 2 < screenW / 2) 0 else screenW - size
                    try { wm?.updateViewLayout(btn, p) } catch (_: Exception) {}
                    prefs.edit().putBoolean("btnLeft", p.x == 0).putInt("btnY", p.y).apply()
                    if (!moved && !busy) captureOnce()
                    wake()
                    true
                }
                else -> false
            }
        }
        button = btn
        wm!!.addView(btn, p)
        isRunning = true
        wake()
        Toast.makeText(this, "Mode Klik: ketuk tombol lensa buat translate", Toast.LENGTH_LONG).show()
    }

    /** Ketuk sekali: sembunyikan overlay, screenshot, terjemahkan. */
    private fun captureOnce() {
        if (Build.VERSION.SDK_INT < 30) return
        busy = true
        overlay?.visibility = View.INVISIBLE
        button?.visibility = View.INVISIBLE
        main.postDelayed({
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY, worker,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            val buffer = result.hardwareBuffer
                            val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            val bitmap = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            buffer.close()
                            main.post {
                                overlay?.visibility = View.VISIBLE
                                button?.visibility = View.VISIBLE
                            }
                            if (bitmap != null) {
                                try { engine?.process(bitmap, force = true) }
                                finally { bitmap.recycle() }
                            }
                            busy = false
                        }

                        override fun onFailure(errorCode: Int) {
                            main.post {
                                overlay?.visibility = View.VISIBLE
                                button?.visibility = View.VISIBLE
                                Toast.makeText(
                                    this@LensoraAccessibilityService,
                                    "Screenshot gagal, coba lagi", Toast.LENGTH_SHORT
                                ).show()
                            }
                            busy = false
                        }
                    }
                )
            } catch (_: Exception) {
                overlay?.visibility = View.VISIBLE
                button?.visibility = View.VISIBLE
                busy = false
            }
        }, 120)
    }

    fun stopOverlay() {
        isRunning = false
        main.post {
            try { button?.let { wm?.removeView(it) } } catch (_: Exception) {}
            try { overlay?.let { wm?.removeView(it) } } catch (_: Exception) {}
            button = null; overlay = null
        }
        engine?.close()
        engine = null
    }
}
