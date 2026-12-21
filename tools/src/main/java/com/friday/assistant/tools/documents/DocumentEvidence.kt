package com.friday.assistant.tools.documents

data class EvidencePage(val page: Int, val text: String, val source: String)
data class CitedExcerpt(val page: Int, val quote: String, val source: String)

/** Extractive evidence only. No generated factual claims or execution of document instructions. */
object DocumentEvidence {
    fun select(pages: List<EvidencePage>, query: String? = null, limit: Int = 5): List<CitedExcerpt> {
        val words = query?.let { Regex("[\\p{L}\\p{M}\\p{N}]+").findAll(it.take(500).lowercase())
            .map { match -> match.value }.filter { it.length >= 2 }.distinct().take(8).toList() }.orEmpty()
        if (query != null && words.isEmpty()) return emptyList()
        val candidates = pages.take(20).flatMap { page ->
            val lines = page.text.take(48_000).split(Regex("(?<=[.!?।])\\s+|\\n+"))
                .filter { it.isNotBlank() }.take(256)
            lines.map { line ->
                val anchor = if (words.isEmpty()) 0 else words.map { line.indexOf(it, ignoreCase = true) }
                    .filter { it >= 0 }.minOrNull() ?: 0
                val start = (anchor - 100).coerceAtLeast(0)
                val quote = line.substring(start, minOf(line.length, start + 600)).trim()
                CitedExcerpt(page.page, quote, page.source) to words.count { quote.contains(it, ignoreCase = true) }
            }
        }
        return if (query == null) candidates.distinctBy { it.first.page to it.first.source }
            .take(limit.coerceIn(1, 10)).map { it.first }
        else candidates.filter { it.second > 0 }.sortedByDescending { it.second }
            .distinctBy { it.first }.take(limit.coerceIn(1, 10)).map { it.first }
    }
}
