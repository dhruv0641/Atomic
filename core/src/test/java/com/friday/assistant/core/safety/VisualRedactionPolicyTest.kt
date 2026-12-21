package com.friday.assistant.core.safety

import org.junit.Assert.*
import org.junit.Test

class VisualRedactionPolicyTest {
    private fun line(text: String, y: Int = 10, confidence: Float = 95f) =
        VisualTextLine(text, VisualBounds(10, y, 190, y + 20), confidence)

    @Test fun masksSensitiveLinesAndFollowingValuesWithPadding() {
        val lines = listOf(line("Email:", 10), line("person@example.com", 40), line("Welcome", 70))
        val plan = VisualRedactionPolicy.plan(200, 100, lines.joinToString("\n") { it.text }, lines, true)
        assertFalse(plan.fullFrame)
        assertEquals(listOf(VisualBounds(2, 2, 198, 38), VisualBounds(2, 32, 198, 68)), plan.regions)
        assertFalse(plan.regions.any { it.top == 62 })
    }

    @Test fun uncertainMissingAndUnlocatedOcrFailClosed() {
        listOf(
            VisualRedactionPolicy.plan(200, 100, "Welcome", listOf(line("Welcome", confidence = 40f)), true),
            VisualRedactionPolicy.plan(200, 100, "Welcome", emptyList(), true),
            VisualRedactionPolicy.plan(200, 100, "Welcome hidden", listOf(line("Welcome")), true),
            VisualRedactionPolicy.plan(200, 100, "Welcome", listOf(line("Welcome")), false)
        ).forEach { assertTrue(it.fullFrame); assertEquals(listOf(VisualBounds(0, 0, 200, 100)), it.regions) }
    }

    @Test fun detectsIndicDigitsCredentialsAndContactInformation() {
        listOf("OTP is 123456", "Card 4111 1111 1111 1111", "Phone +91 98765 43210",
            "आधार १२३४ ५६७८ ९०१२", "મોબાઇલ ૯૮૭૬૫૪૩૨૧૦", "person@example.com",
            "password: ExampleOnly").forEach { assertTrue(VisualRedactionPolicy.isSensitive(it)) }
        assertFalse(VisualRedactionPolicy.isSensitive("The weather is clear"))
    }

    @Test fun manualMasksRemainAndInvalidCoordinatesAreRejected() {
        val rect = VisualBounds(50, 40, 100, 80)
        val plan = VisualRedactionPolicy.plan(200, 100, "Welcome", listOf(line("Welcome")), true, listOf(rect))
        assertEquals(listOf(rect), plan.regions)
        assertEquals(setOf(VisualMaskReason.MANUAL), plan.reasons)
        try {
            VisualRedactionPolicy.plan(200, 100, "Welcome", listOf(line("Welcome")), true,
                listOf(VisualBounds(-1, 0, 20, 20)))
            fail("Out-of-image masks were accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
