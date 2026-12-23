package app.lensora

import android.content.Context
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** OCR unbundled: model diunduh Play services sekali, bukan nempel APK. */
object OcrModels {

    // OCR hanya Latin/Jepang/Korea/China; bahasa sumber lain memakai
    // Latin (huruf Arab/Hindi/Thailand/dll jujur belum terbaca).
    fun recognizersFor(lang: String): List<TextRecognizer> = when (lang) {
        "ja" -> listOf(TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()))
        "ko" -> listOf(TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()))
        "zh", "zh-CN", "zh-TW" -> listOf(TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()))
        "auto" -> listOf(
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS),
            TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        )
        else -> listOf(TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS))
    }

    /**
     * Pastikan model OCR bahasa ini terunduh. [onReady] dipanggil bila
     * sudah siap, [onDownloading] bila unduhan baru dimulai/gagal.
     */
    fun ensureDownloaded(
        context: Context,
        lang: String,
        onReady: () -> Unit = {},
        onDownloading: () -> Unit = {}
    ) {
        val recognizers = recognizersFor(lang)
        val client = ModuleInstall.getClient(context)
        var pending = recognizers.size
        fun done() {
            recognizers.forEach { it.close() }
        }
        for (rec in recognizers) {
            client.areModulesAvailable(rec)
                .addOnSuccessListener { response ->
                    if (response.areModulesAvailable()) {
                        if (--pending == 0) { done(); onReady() }
                    } else {
                        val request = ModuleInstallRequest.newBuilder()
                            .addApi(rec)
                            .build()
                        client.installModules(request)
                            .addOnSuccessListener {
                                if (--pending == 0) { done(); onReady() }
                            }
                            .addOnFailureListener {
                                if (--pending == 0) { done(); onDownloading() }
                            }
                        onDownloading()
                    }
                }
                .addOnFailureListener {
                    if (--pending == 0) { done(); onDownloading() }
                }
        }
    }
}
