package com.example.service.ocr

/** Locale-tolerant number parsing for OCR text (currency symbols, thousands/decimal separators). */
object OcrNumberParser {
    private val CURRENCY_CODES = listOf(
        "TZS", "KES", "UGX", "GHS", "ZMW", "NGN", "ZAR", "USD", "EUR", "GBP", "BWP", "MWK", "RWF", "XAF", "XOF", "ETB"
    )
    private val SYMBOLS = listOf("KSh", "Ksh", "TSh", "Tsh", "USh", "GH₵", "GHS", "₦", "₵", "$", "€", "£", "R")

    private val AMOUNT = Regex("""\d{1,3}(?:[ ,.\u00A0\u202F]\d{3})*(?:[.,]\d{1,2})?|\d+(?:[.,]\d{1,2})?""")

    fun currencyOf(text: String): String? {
        val up = text.uppercase()
        CURRENCY_CODES.firstOrNull { Regex("(^|[^A-Z])$it([^A-Z]|$)").containsMatchIn(up) }?.let { return it }
        return when {
            text.contains("KSh", true) -> "KES"
            text.contains("TSh", true) -> "TZS"
            text.contains("USh", true) -> "UGX"
            text.contains("₦") -> "NGN"
            text.contains("GH₵") || text.contains("₵") -> "GHS"
            text.contains("€") -> "EUR"
            text.contains("£") -> "GBP"
            text.contains("$") -> "USD"
            else -> null
        }
    }

    /**
     * Parses a money amount. Rules:
     *  - "1,234.50" -> 1234.5, "1.234,50" -> 1234.5, "1 234,50" -> 1234.5
     *  - a single separator followed by exactly 3 digits is a thousands separator ("1,234" -> 1234)
     *  - a single separator followed by 1-2 digits is a decimal separator ("12,5" -> 12.5)
     * Returns null when no plausible number exists or the text holds several unrelated numbers.
     */
    fun parseAmount(raw: String): Double? {
        var s = raw
        for (c in CURRENCY_CODES) s = s.replace(c, " ", ignoreCase = true)
        for (c in SYMBOLS) s = s.replace(c, " ")
        val matches = AMOUNT.findAll(s).map { it.value.trim() }.filter { it.any(Char::isDigit) }.toList()
        if (matches.size != 1) return null
        return normalise(matches[0])
    }

    private fun normalise(token: String): Double? {
        var t = token.replace('\u00A0', ' ').replace('\u202F', ' ').trim()
        val lastDot = t.lastIndexOf('.')
        val lastComma = t.lastIndexOf(',')
        t = when {
            lastDot >= 0 && lastComma >= 0 -> {
                val decimalIsDot = lastDot > lastComma
                if (decimalIsDot) t.replace(",", "").replace(" ", "")
                else t.replace(".", "").replace(" ", "").replace(',', '.')
            }
            lastDot >= 0 || lastComma >= 0 -> {
                val sep = if (lastDot >= 0) '.' else ','
                val count = t.count { it == sep }
                val digitsAfter = t.length - 1 - t.lastIndexOf(sep)
                if (count > 1 || digitsAfter == 3) t.replace(sep.toString(), "").replace(" ", "")
                else t.replace(sep, '.').replace(" ", "")
            }
            else -> t.replace(" ", "")
        }
        return t.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
    }

    private val MULT = Regex("""^\s*(\d{1,4}(?:[.,]\d{1,2})?)\s*[xX×]\s*$""")

    /** Parses a pure multiplier label such as "2.35x" / "2,35 x". Requires the x/× marker. */
    fun parseMultiplierLabel(raw: String): Double? {
        val m = MULT.find(raw.trim()) ?: return null
        return m.groupValues[1].replace(',', '.').toDoubleOrNull()?.takeIf { it >= 1.0 && it < 100000.0 }
    }

    /** Parses a bare target number such as "2.00" or "2.00x" (for the Auto Cash Out input). */
    fun parseTargetValue(raw: String): Double? {
        val t = raw.trim().trimEnd('x', 'X', '×', '✕', '✖', '*').trim()
        if (!Regex("""\d{1,4}([.,]\d{1,2})?""").matches(t)) return null
        return t.replace(',', '.').toDoubleOrNull()?.takeIf { it >= 1.01 }
    }
}
