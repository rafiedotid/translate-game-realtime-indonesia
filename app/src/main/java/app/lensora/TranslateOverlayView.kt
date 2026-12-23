package app.lensora

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.max
import kotlin.math.min

data class Box(val rect: RectF, val text: String)

class TranslateOverlayView(context: Context) : View(context) {
    @Volatile var boxes: List<Box> = emptyList()

    // Opak penuh: teks asli di bawahnya harus tertutup total, bukan tembus.
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(16, 16, 24) }
    private val fg = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val padX = 6f * d
        val padY = 3f * d
        for (box in boxes) {
            // Kotak menutup bounding box teks asli persis, dilebihkan sedikit.
            val r = RectF(box.rect).apply { inset(-padX, -padY) }
            r.left = max(0f, r.left); r.top = max(0f, r.top)
            r.right = min(width.toFloat(), r.right)
            if (r.width() < 24f * d || r.height() < 10f * d) continue
            val textW = (r.width() - padX * 2).toInt().coerceAtLeast(1)

            // Cari ukuran font terbesar yang muat di kotak, maks 3 baris.
            val maxSize = min(26f * d, max(12f * d, r.height() * 0.78f))
            val minSize = 10.5f * d
            var layout = layoutFor(box.text, textW, maxSize)
            var size = maxSize
            while (size > minSize && layout.height + padY * 2 > r.height()) {
                size -= 0.5f * d
                layout = layoutFor(box.text, textW, size)
            }
            // Font sudah paling kecil tapi belum muat: kotak diperpanjang
            // ke bawah secukupnya (maks 2,2x tinggi asli) daripada teks
            // meluber keluar kotak.
            val needH = layout.height + padY * 2
            if (needH > r.height()) {
                r.bottom = min(height.toFloat(), r.top + min(needH, r.height() * 2.2f))
            }
            canvas.drawRoundRect(r, 4f * d, 4f * d, bg)
            canvas.save()
            canvas.clipRect(r)
            canvas.translate(r.left + padX, r.top + max(padY, (r.height() - layout.height) / 2f))
            layout.draw(canvas)
            canvas.restore()
        }
    }

    private fun layoutFor(text: String, width: Int, size: Float): StaticLayout {
        fg.textSize = size
        return StaticLayout.Builder.obtain(text, 0, text.length, fg, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.05f)
            .setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
    }
}
