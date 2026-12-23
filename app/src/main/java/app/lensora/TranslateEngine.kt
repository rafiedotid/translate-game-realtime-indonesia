package app.lensora

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Mesin OCR + translate bersama. Dipakai mode Klik lewat
 * AccessibilityService.takeScreenshot (tanpa foreground service /
 * notifikasi persisten) dan mode Real time lewat MediaProjection.
 * Mesin online tidak pernah menyentuh ML Kit Translate, jadi tidak
 * mengunduh model bahasa; model hanya diunduh bila engineName=mlkit.
 */
class TranslateEngine(
    private val context: Context,
    private val lang: String,
    private val target: String,
    private val engineName: String,
    private val screenW: Int,
    private val screenH: Int,
    private val onBoxes: (List<Box>) -> Unit
) {
    private val cache = ConcurrentHashMap<String, String>()
    private val translators = ConcurrentHashMap<String, Translator>()
    private val ready = ConcurrentHashMap.newKeySet<String>()
    private val main = Handler(Looper.getMainLooper())
    private var lastHash = 0L
    private var lastShown = ""

    fun clear() {
        lastHash = 0; lastShown = ""; lastBoxes = emptyList(); candidateSig = ""
    }

    fun close() {
        translators.values.forEach { it.close() }
        recognizerList?.forEach { it.close() }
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

    /** Translator ML Kit; null bila mesin online atau bahasa di luar
     *  subset ML Kit. Mesin online tidak boleh memicu unduhan model. */
    private fun translatorFor(code: String): Translator? {
        if (engineName != "mlkit") return null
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
                            context, "Model bahasa gagal diunduh, cek internet",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            t
        }
    }

    fun warmUpModels() {
        // Model translate ML Kit hanya diunduh bila user memilih ML Kit.
        // Mesin online tidak boleh memicu unduhan en_xx.zip sama sekali.
        if (engineName == "mlkit") {
            val codes = if (lang == "auto") listOf("en", "ja") else listOf(lang)
            codes.forEach { translatorFor(it) }
        }
        OcrModels.ensureDownloaded(
            context, lang,
            onDownloading = {
                main.post {
                    Toast.makeText(
                        context, "Model OCR lagi diunduh, tunggu sebentar",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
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

    private fun webCode(code: String) = Languages.onlineCode(engineName, code)

    private fun httpGet(url: String): String? = try {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 4000; conn.readTimeout = 4000
        conn.setRequestProperty("User-Agent", "Lensora/1.4")
        if (conn.responseCode !in 200..299) null
        else conn.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Exception) { null }

    private fun httpPostJson(url: String, json: String): String? = try {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 4000; conn.readTimeout = 4000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("User-Agent", "Lensora/1.4")
        conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode !in 200..299) null
        else conn.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Exception) { null }

    /** Mesin online pilihan user; tanpa fallback ML Kit. */
    private fun translateOnline(code: String, text: String): String? {
        val q = java.net.URLEncoder.encode(text, "UTF-8")
        return when (engineName) {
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
                // Endpoint publik bisa menolak tanpa API key -> null.
                // Tidak fallback ML Kit supaya tidak unduh model.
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
        if (engineName != "mlkit") {
            // Online gagal/limit: berhenti di sini. Jangan sentuh ML Kit,
            // karena translatorFor() akan mengunduh model bahasa.
            return translateOnline(code, text)
        }
        val translator = translatorFor(code) ?: run {
            // Bahasa di luar subset ML Kit: jujur, sarankan mesin online.
            val now = System.currentTimeMillis()
            if (now - ocrToastAt > 15000) {
                ocrToastAt = now
                main.post {
                    Toast.makeText(
                        context,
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

    fun process(bitmap: Bitmap, force: Boolean = false) {
        forceNextApply = force
        val h = hashOf(bitmap)
        if (h == lastHash && !force) return
        lastHash = h
        val sx = bitmap.width.toFloat() / screenW
        val sy = bitmap.height.toFloat() / screenH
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
                            context, "Model OCR lagi diunduh, tunggu sebentar",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                OcrModels.ensureDownloaded(context, lang)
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
            val key = "$engineName|$code>$target|${block.text}"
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
        main.post { onBoxes(boxes) }
    }

}
