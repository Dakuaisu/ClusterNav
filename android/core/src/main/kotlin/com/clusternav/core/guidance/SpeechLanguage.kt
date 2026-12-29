package com.clusternav.core.guidance

import java.util.Locale

enum class SpeechLanguage {
    ENGLISH,
    SPANISH;

    companion object {
        fun fromCode(code: String?): SpeechLanguage =
            if (code?.lowercase(Locale.ROOT)?.startsWith("es") == true) SPANISH else ENGLISH
    }
}

data class SpokenLine(val english: String, val spanish: String) {
    fun text(language: SpeechLanguage): String =
        if (language == SpeechLanguage.SPANISH) spanish else english
}
