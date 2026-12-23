package app.lensora

/** Daftar bahasa Lensora. Mesin online (Google/MyMemory/LibreTranslate)
 *  mendukung hampir semuanya; ML Kit offline subset-nya (lihat
 *  [mlKitCode]). OCR hanya Latin/Jepang/Korea/China. */
object Languages {
    val all: List<Pair<String, String>> = listOf(
        "id" to "Indonesia", "en" to "Inggris", "ja" to "Jepang",
        "ko" to "Korea", "zh-CN" to "China Sederhana",
        "zh-TW" to "China Tradisional", "ar" to "Arab", "hi" to "Hindi",
        "es" to "Spanyol", "fr" to "Prancis", "de" to "Jerman",
        "ru" to "Rusia", "pt" to "Portugis", "it" to "Italia",
        "nl" to "Belanda", "tr" to "Turki", "vi" to "Vietnam",
        "th" to "Thailand", "ms" to "Melayu", "tl" to "Tagalog",
        "bn" to "Bengali", "ur" to "Urdu", "fa" to "Persia",
        "uk" to "Ukraina", "pl" to "Polandia", "sv" to "Swedia",
        "da" to "Denmark", "no" to "Norwegia", "fi" to "Finlandia",
        "cs" to "Ceko", "el" to "Yunani", "he" to "Ibrani",
        "ro" to "Rumania", "hu" to "Hungaria", "bg" to "Bulgaria",
        "hr" to "Kroasia", "sk" to "Slowakia", "sl" to "Slovenia",
        "lt" to "Lituania", "lv" to "Latvia", "et" to "Estonia",
        "ca" to "Katalan", "ta" to "Tamil", "te" to "Telugu",
        "mr" to "Marathi", "gu" to "Gujarati", "kn" to "Kannada",
        "jw" to "Jawa", "su" to "Sunda", "sw" to "Swahili",
        "af" to "Afrikaans", "sq" to "Albania", "is" to "Islandia",
        "ga" to "Irlandia", "cy" to "Welsh", "mt" to "Malta",
        "mk" to "Makedonia", "be" to "Belarusia", "ka" to "Georgia",
        "eo" to "Esperanto", "gl" to "Galicia", "ht" to "Kreol Haiti"
    )

    fun label(code: String): String =
        if (code == "auto") "Otomatis"
        else all.firstOrNull { it.first == code }?.second ?: code

    /** Kode ML Kit Translate, null bila ML Kit tidak mendukung. */
    fun mlKitCode(code: String): String? = when (code) {
        "zh-CN", "zh-TW", "zh" -> "zh"
        "jw", "su" -> null
        else -> if (code in mlKitSupported) code else null
    }

    private val mlKitSupported = setOf(
        "af", "ar", "be", "bg", "bn", "ca", "cs", "cy", "da", "de", "el",
        "en", "eo", "es", "et", "fa", "fi", "fr", "ga", "gl", "gu", "he",
        "hi", "hr", "ht", "hu", "id", "is", "it", "ja", "ka", "kn", "ko",
        "lt", "lv", "mk", "mr", "ms", "mt", "nl", "no", "pl", "pt", "ro",
        "ru", "sk", "sl", "sq", "sv", "sw", "ta", "te", "th", "tl", "tr",
        "uk", "ur", "vi"
    )

    /** Kode per mesin online. */
    fun onlineCode(engine: String, code: String): String = when (engine) {
        "libre" -> when (code) {
            "zh-CN" -> "zh"; "zh-TW" -> "zt"; "jw" -> "jw"; else -> code
        }
        "mymemory" -> when (code) { "jw" -> "jv"; else -> code }
        else -> code // Google: zh-CN/zh-TW/tl/jw apa adanya
    }
}
