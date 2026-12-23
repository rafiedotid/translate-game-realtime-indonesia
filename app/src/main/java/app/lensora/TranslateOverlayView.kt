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

/**
 * Satu terjemahan di posisi teks asli. [bgColor] warna latar dominan di
 * sekitar teks asli (disampling dari frame), [textColor] warna kontrasnya,
 * [lineH] tinggi satu baris teks asli, [center] rata tengah (label/dialog)
 * atau kiri (paragraf).
 */
data class Box(
    val rect: RectF,
    val text: String,
    val bgColor: Int = Color.rgb(16, 16, 24),
    val textColor: Int = Color.WHITE,
    val lineH: Float = 0f,
    val center: Boolean = false
)

class TranslateOverlayView(context: Context) : View(context) {
    @Volatile var boxes: List<Box> = emptyList()

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fg = TextPaint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val padX = 4f * d
        val padY = 2f * d
        for (box in boxes) {
            // Kotak menyatu latar: diisi warna latar asli di sekitar teks,
            // bukan kotak gelap. Sedikit dilebihkan supaya teks asli
            // tertutup total.
            var r = RectF(box.rect).apply { inset(-padX, -padY) }
            r.left = max(0f, r.left); r.top = max(0f, r.top)
            r.right = min(width.toFloat(), r.right)
            r.bottom = min(height.toFloat(), r.bottom)
            if (r.width() < 24f * d || r.height() < 10f * d) continue

            // Ukuran font setinggi teks asli.
            val origLineH = if (box.lineH > 0f) box.lineH else r.height()
            val baseSize = (origLineH * 0.82f).coerceIn(10f * d, 40f * d)
            val minSize = max(9f * d, baseSize * 0.62f)

            // Terjemahan lebih panjang: kotak boleh melebar sedikit
            // (maks 1,7x, tidak menabrak blok lain / tepi layar) sebelum
            // font dikecilkan.
            val maxW = min(width.toFloat(), r.width() * 1.7f)
            var layout = layoutFor(box, (r.width() - padX * 2).toInt(), baseSize)
            if (layout.lineCount > 1 && r.width() < maxW) {
                val wantW = min(maxW, fg.measureText(box.text) + padX * 2)
                if (wantW > r.width()) {
                    val grown = grow(box, r, wantW, padX)
                    if (grown.width() > r.width()) {
                        r = grown
                        layout = layoutFor(box, (r.width() - padX * 2).toInt(), baseSize)
                    }
                }
            }
            // Masih belum muat tingginya: kecilkan font seperlunya.
            var size = baseSize
            while (size > minSize && layout.height + padY * 2 > r.height() * 1.15f) {
                size -= 0.5f * d
                layout = layoutFor(box, (r.width() - padX * 2).toInt(), size)
            }
            // Tetap belum muat: kotak memanjang ke bawah secukupnya,
            // berhenti sebelum blok lain di bawahnya.
            val needH = layout.height + padY * 2
            if (needH > r.height()) {
                var bottom = min(height.toFloat(), r.top + min(needH, r.height() * 2f))
                for (other in boxes) {
                    if (other === box) continue
                    val o = other.rect
                    if (o.top > r.top && o.top < bottom &&
                        o.left < r.right && o.right > r.left
                    ) bottom = min(bottom, o.top - 2f * d)
                }
                if (bottom > r.bottom) r.bottom = bottom
            }

            bg.color = box.bgColor
            canvas.drawRoundRect(r, 3f * d, 3f * d, bg)
            canvas.save()
            canvas.clipRect(r)
            canvas.translate(r.left + padX, r.top + max(padY, (r.height() - layout.height) / 2f))
            layout.draw(canvas)
            canvas.restore()
        }
    }

    /** Lebarkan kotak: simetris bila rata tengah, ke kanan bila rata kiri,
     *  berhenti sebelum blok lain yang sejajar. */
    private fun grow(box: Box, r: RectF, wantW: Float, padX: Float): RectF {
        val extra = wantW - r.width()
        var left = if (box.center) r.left - extra / 2f else r.left
        var right = if (box.center) r.right + extra / 2f else r.right + extra
        left = max(0f, left); right = min(width.toFloat(), right)
        for (other in boxes) {
            if (other === box) continue
            val o = other.rect
            val sameRow = o.top < r.bottom && o.bottom > r.top
            if (!sameRow) continue
            if (o.right <= r.left && o.right > left) left = o.right + padX
            if (o.left >= r.right && o.left < right) right = o.left - padX
        }
        return RectF(left, r.top, max(right, r.right), r.bottom)
    }

    private fun layoutFor(box: Box, width: Int, size: Float): StaticLayout {
        fg.color = box.textColor
        fg.textSize = size
        return StaticLayout.Builder.obtain(box.text, 0, box.text.length, fg, max(1, width))
            .setAlignment(
                if (box.center) Layout.Alignment.ALIGN_CENTER
                else Layout.Alignment.ALIGN_NORMAL
            )
            .setLineSpacing(0f, 1.05f)
            .setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
    }
}
