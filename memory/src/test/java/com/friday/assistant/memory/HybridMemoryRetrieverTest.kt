package com.friday.assistant.memory

import com.friday.assistant.core.memory.MemoryItem
import org.junit.Assert.*
import org.junit.Test

class HybridMemoryRetrieverTest {
    private val now = 10_000_000L
    private fun item(id: Long, key: String, content: String) =
        MemoryItem(id = id, key = key, content = content, updatedAtMs = now)

    @Test fun exactKeysBeatPinnedKeywordMatchesAndUnrelatedRowsAreExcluded() {
        val exact = item(1, "coffee_order", "Oat milk latte")
        val keyword = item(2, "breakfast", "Coffee and toast").copy(pinned = true)
        val unrelated = item(3, "travel", "Train to Delhi").copy(pinned = true)
        assertEquals(listOf(1L, 2L), HybridMemoryRetriever.rank("coffee order",
            listOf(unrelated, keyword, exact), 5, now).map { it.id })
        assertTrue(HybridMemoryRetriever.rank("zzzqqq", listOf(exact), 5, now).isEmpty())
    }

    @Test fun unicodeWordsAndLocalSpellingSimilarityWork() {
        assertEquals(listOf("ગુજરાતી", "हिन्दी"), HybridMemoryRetriever.tokens("ગુજરાતી हिन्दी"))
        val coffee = item(1, "coffee", "coffee")
        assertEquals(listOf(coffee), HybridMemoryRetriever.rank("cofffee", listOf(coffee), 5, now))
    }

    @Test fun privacyExpiryOwnershipAndConfidenceFailClosed() {
        val base = item(1, "coffee", "coffee")
        val blocked = listOf(base.copy(sensitivity = "SENSITIVE"),
            base.copy(sensitivity = "UNKNOWN"), base.copy(owner = "someone-else"),
            base.copy(deletionStatus = "DELETED"), base.copy(expiresAtMs = now),
            base.copy(confidence = 0.49), base.copy(confidence = Double.NaN))
        assertTrue(HybridMemoryRetriever.rank("coffee", blocked, 5, now).isEmpty())
        assertTrue(HybridMemoryRetriever.rank("", listOf(base), 5, now).isEmpty())
        assertTrue(HybridMemoryRetriever.rank("coffee", listOf(base), 0, now).isEmpty())
    }

    @Test fun recencyImportanceAndStableTiesOrderEquallyRelevantRows() {
        val recent = item(2, "coffee", "coffee").copy(importance = 1.0)
        val older = item(1, "coffee", "coffee").copy(updatedAtMs = 0, importance = 0.0)
        assertEquals(listOf(recent, older), HybridMemoryRetriever.rank("coffee",
            listOf(older, recent), 5, now))
        assertEquals(50, HybridMemoryRetriever.rank("coffee",
            (1L..100L).map { item(it, "coffee", "coffee") }, 1000, now).size)
    }
}
