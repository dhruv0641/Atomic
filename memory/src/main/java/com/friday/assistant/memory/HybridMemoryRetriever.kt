package com.friday.assistant.memory

import com.friday.assistant.core.memory.MemoryItem
import java.text.Normalizer
import java.util.Locale
import kotlin.math.sqrt

/**
 * Bounded, entirely local lexical retrieval. Feature-hashed character embeddings
 * provide spelling similarity, not trained semantic understanding. No vector is persisted.
 */
internal object HybridMemoryRetriever {
    private const val DIMENSIONS = 256
    fun tokens(text: String): List<String> = Regex("[\\p{L}\\p{M}\\p{N}]+")
        .findAll(Normalizer.normalize(text.take(4096), Normalizer.Form.NFKC).lowercase(Locale.ROOT))
        .map { it.value }.filter { it.length >= 2 }.distinct().take(8).toList()

    fun eligible(item: MemoryItem, now: Long): Boolean =
        item.category != com.friday.assistant.core.memory.MemoryCategory.DOCUMENT &&
            item.owner == "local" && item.deletionStatus == "ACTIVE" &&
            item.sensitivity in setOf("PUBLIC", "PRIVATE") &&
            (item.expiresAtMs?.let { it > now } ?: true) &&
            item.confidence.isFinite() && item.confidence >= 0.5

    fun rank(query: String, candidates: List<MemoryItem>, limit: Int, now: Long): List<MemoryItem> {
        val words = tokens(query)
        if (words.isEmpty() || limit <= 0) return emptyList()
        val normalized = words.joinToString(" ")
        val queryVector = vector(normalized)
        return candidates.take(1024).filter { eligible(it, now) }.mapNotNull { item ->
            val key = tokens(item.key).joinToString(" ")
            val contentWords = tokensForContent(item.content)
            val allWords = tokensForContent(item.key + " " + item.content)
            val overlap = words.count { it in allWords }.toDouble() / words.size
            val entity = words.count { it in tokens(item.key) }.toDouble() / words.size
            val exact = key == normalized || contentWords.joinToString(" ") == normalized
            val similarity = cosine(queryVector, vector(allWords.joinToString(" ")))
            // Pins/recency cannot turn an unrelated memory into a result.
            if (!exact && overlap == 0.0 && similarity < 0.65) return@mapNotNull null
            val ageDays = (now - item.updatedAtMs).coerceAtLeast(0).toDouble() / 86_400_000
            val importance = item.importance.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
            val score = (if (exact) 100.0 else 0.0) + overlap * 20 + entity * 10 +
                similarity * 5 + 1.0 / (1 + ageDays / 30) + importance +
                (if (item.pinned) 0.5 else 0.0)
            item to score
        }.sortedWith(compareByDescending<Pair<MemoryItem, Double>> { it.second }
            .thenByDescending { it.first.updatedAtMs }.thenBy { it.first.id })
            .take(limit.coerceAtMost(50)).map { it.first }
    }

    private fun tokensForContent(text: String): List<String> =
        Regex("[\\p{L}\\p{M}\\p{N}]+").findAll(
            Normalizer.normalize(text.take(4096), Normalizer.Form.NFKC).lowercase(Locale.ROOT))
            .map { it.value }.take(256).toList()

    private fun vector(text: String): DoubleArray {
        val result = DoubleArray(DIMENSIONS)
        val bounded = text.take(4096)
        for (index in 0 until (bounded.length - 2).coerceAtLeast(0)) {
            val hash = bounded.substring(index, index + 3).hashCode()
            result[(hash and Int.MAX_VALUE) % DIMENSIONS] += if (hash and 256 == 0) 1.0 else -1.0
        }
        return result
    }

    private fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var aa = 0.0
        var bb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        return if (aa == 0.0 || bb == 0.0) 0.0 else dot / sqrt(aa * bb)
    }
}
