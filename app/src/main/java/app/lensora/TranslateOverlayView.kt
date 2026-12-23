package app.lensora

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

data class Box(val rect: RectF, val text: String)

class TranslateOverlayView(context: Context) : View(context) {
    @Volatile var boxes: List<Box> = emptyList()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 18, 18, 28) }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        for (box in boxes) {
            val r = RectF(box.rect).apply { inset(-4f * density, -2f * density) }
            canvas.drawRoundRect(r, 6f * density, 6f * density, bg)
            var size = (r.height() * 0.72f).coerceIn(11f * density, 26f * density)
            fg.textSize = size
            while (fg.measureText(box.text) > r.width() - 8f * density && size > 9f * density) {
                size -= density
                fg.textSize = size
            }
            val y = r.centerY() - (fg.descent() + fg.ascent()) / 2f
            canvas.drawText(box.text, r.left + 4f * density, y, fg)
        }
    }
}
