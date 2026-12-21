package com.friday.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationContextTrackerTest {

    @Test
    fun resolvesOrdinalChoicesAndPronounsAcrossTurns() {
        val tracker = ConversationContextTracker()
        tracker.recordTurn(
            isUser = true,
            text = "Call Rahul and summarize the PDF",
            personRef = "Rahul",
            listChoices = listOf("Internship_Certificate.pdf", "Offer_Letter.pdf")
        )

        val secondChoice = tracker.resolveFollowUp("Open the second one")
        assertTrue(secondChoice is ConversationContextTracker.FollowUpResolution.ResolvedUtterance)
        val choicePrompt = (secondChoice as ConversationContextTracker.FollowUpResolution.ResolvedUtterance).rewrittenPrompt
        assertTrue(choicePrompt.contains("Offer_Letter.pdf"))

        val pronoun = tracker.resolveFollowUp("Send it to him instead")
        assertTrue(pronoun is ConversationContextTracker.FollowUpResolution.ResolvedUtterance)
        val pronounPrompt = (pronoun as ConversationContextTracker.FollowUpResolution.ResolvedUtterance).rewrittenPrompt
        assertTrue(pronounPrompt.contains("Rahul"))
    }

    @Test
    fun resolvesRepeatCorrectionAndCancelSwitch() {
        val tracker = ConversationContextTracker()
        tracker.recordTurn(isUser = true, text = "Set an alarm for 7 am")

        val repeated = tracker.resolveFollowUp("Do the same for tomorrow")
        assertTrue(repeated is ConversationContextTracker.FollowUpResolution.ResolvedUtterance)
        val repPrompt = (repeated as ConversationContextTracker.FollowUpResolution.ResolvedUtterance).rewrittenPrompt
        assertTrue(repPrompt.contains("Set an alarm for 7 am"))
        assertTrue(repPrompt.contains("tomorrow"))

        val corrected = tracker.resolveFollowUp("No, I meant 7:30 am")
        assertTrue(corrected is ConversationContextTracker.FollowUpResolution.ResolvedUtterance)
        assertTrue(
            (corrected as ConversationContextTracker.FollowUpResolution.ResolvedUtterance)
                .rewrittenPrompt.contains("7:30 am")
        )

        val switchCmd = tracker.resolveFollowUp("Cancel that and open WhatsApp")
        assertTrue(switchCmd is ConversationContextTracker.FollowUpResolution.CancelActiveAndSwitch)
        assertEquals(
            "open WhatsApp",
            (switchCmd as ConversationContextTracker.FollowUpResolution.CancelActiveAndSwitch).newPrompt
        )
    }

    @Test
    fun adaptiveWindowExpandsForPendingChoicesAndShrinksOnSilentTurns() {
        val tracker = ConversationContextTracker()
        val normal = tracker.computeAdaptiveWindowMs(12_000L, hasPendingChoicesOrConfirmation = false, multiStepActive = false)
        val pending = tracker.computeAdaptiveWindowMs(12_000L, hasPendingChoicesOrConfirmation = true, multiStepActive = false)
        assertEquals(12_000L, normal)
        assertTrue(pending > normal)

        tracker.recordSilentTurn()
        val afterSilence = tracker.computeAdaptiveWindowMs(12_000L, hasPendingChoicesOrConfirmation = false, multiStepActive = false)
        assertTrue(afterSilence < normal)
    }
}
