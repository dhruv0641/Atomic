package com.friday.assistant.core.safety

import com.friday.assistant.core.memory.MemorySanitizer

data class VisualBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
data class VisualTextLine(val text: String, val bounds: VisualBounds, val confidence: Float)
enum class VisualMaskReason { SENSITIVE_TEXT, UNCERTAIN_OCR, INCOMPLETE_LAYOUT, MANUAL }
data class VisualRedactionPlan(val regions: List<VisualBounds>, val reasons: Set<VisualMaskReason>, val fullFrame: Boolean)

/** Conservative OCR-assisted masking. A preview still requires human review, including faces. */
object VisualRedactionPolicy {
    private val email = Regex("""[\p{L}\p{N}._%+-]+\s*@\s*[\p{L}\p{N}.-]+\.[\p{L}]{2,}""")
    private val phone = Regex("""(?<!\d)(?:\+?\d[\s().-]*){7,15}(?!\d)""")
    private val labels = Regex("""(?iu)\b(password|passcode|pin|otp|cvv|cvc|token|secret|api[ _-]?key|account|iban|aadhaar|aadhar|passport|address|birth|dob|name|email|phone|mobile)\b|पासवर्ड|ओटीपी|पता|आधार|खाता|जन्म|नाम|फ़ोन|मोबाइल|પાસવર્ડ|ઓટીપી|સરનામું|આધાર|ખાતું|જન્મ|નામ|ફોન|મોબાઇલ""")

    fun plan(width: Int, height: Int, text: String, lines: List<VisualTextLine>,
             layoutComplete: Boolean, manual: List<VisualBounds> = emptyList()): VisualRedactionPlan {
        require(width in 1..2048 && height in 1..2048)
        require(manual.size <= 64 && manual.all { valid(it, width, height) })
        val whole = VisualBounds(0, 0, width, height)
        fun full(reason: VisualMaskReason) = VisualRedactionPlan(listOf(whole), setOf(reason), true)
        if (!layoutComplete || lines.isEmpty() || lines.size > 1024 || text.length > 48_000 ||
            lines.any { !valid(it.bounds, width, height) }) return full(VisualMaskReason.INCOMPLETE_LAYOUT)
        if (lines.any { !it.confidence.isFinite() || it.confidence < 70f })
            return full(VisualMaskReason.UNCERTAIN_OCR)
        // Never trust word coordinates that omit recognized content.
        if (compact(text) != compact(lines.joinToString(" ") { it.text }))
            return full(VisualMaskReason.INCOMPLETE_LAYOUT)
        val sensitive = lines.indices.filter { isSensitive(lines[it].text) }.toMutableSet()
        // Labels and values can be split over successive OCR lines.
        lines.indices.filter { labels.containsMatchIn(normalize(lines[it].text)) }.forEach {
            if (it + 1 < lines.size) sensitive += it + 1
        }
        // A credential or identifier spanning lines has no reliable local box: mask the frame.
        val remaining = lines.filterIndexed { index, _ -> index !in sensitive }.joinToString("\n") { it.text }
        if (isSensitive(remaining)) return full(VisualMaskReason.SENSITIVE_TEXT)
        val regions = sensitive.map { index -> pad(lines[index].bounds, width, height) } + manual
        val reasons = buildSet {
            if (sensitive.isNotEmpty()) add(VisualMaskReason.SENSITIVE_TEXT)
            if (manual.isNotEmpty()) add(VisualMaskReason.MANUAL)
        }
        return VisualRedactionPlan(regions.distinct(), reasons, fullFrame = false)
    }

    fun isSensitive(text: String): Boolean {
        val normalized = normalize(text)
        return hasSensitiveValues(normalized) || labels.containsMatchIn(normalized)
    }

    fun hasSensitiveValues(text: String): Boolean {
        val normalized = normalize(text)
        return MemorySanitizer.sanitize(normalized).redacted || email.containsMatchIn(normalized) ||
            phone.containsMatchIn(normalized)
    }

    private fun compact(text: String): String = normalize(text).filterNot(Char::isWhitespace)
    private fun normalize(text: String): String = buildString {
        text.forEach { char ->
            val digit = Character.digit(char, 10)
            append(if (digit >= 0) ('0'.code + digit).toChar() else char)
        }
    }
    private fun valid(rect: VisualBounds, width: Int, height: Int): Boolean =
        rect.left >= 0 && rect.top >= 0 && rect.right > rect.left && rect.bottom > rect.top &&
            rect.right <= width && rect.bottom <= height
    private fun pad(rect: VisualBounds, width: Int, height: Int): VisualBounds =
        VisualBounds((rect.left - 8).coerceAtLeast(0), (rect.top - 8).coerceAtLeast(0),
            (rect.right + 8).coerceAtMost(width), (rect.bottom + 8).coerceAtMost(height))
}
