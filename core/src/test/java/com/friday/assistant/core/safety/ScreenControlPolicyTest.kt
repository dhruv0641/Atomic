package com.friday.assistant.core.safety

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenControlPolicyTest {

    @Test
    fun `screen control is deny-by-default unless in user allowlist`() {
        assertFalse(ScreenControlPolicy.isAutomationPermitted("com.whatsapp", emptySet()))
        assertTrue(ScreenControlPolicy.isAutomationPermitted("com.whatsapp", setOf("com.whatsapp")))
    }

    @Test
    fun `google pay banking authenticator and password apps are always blocked even if allowlisted`() {
        val forcedAllowlist = setOf(
            "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app",
            "net.one97.paytm",
            "com.google.android.apps.authenticator2",
            "com.x8bit.bitwarden",
            "com.onepassword.android",
            "com.sbi.lotusintouch",
            "com.whatsapp"
        )

        assertFalse(ScreenControlPolicy.isAutomationPermitted("com.google.android.apps.nbu.paisa.user", forcedAllowlist))
        assertFalse(ScreenControlPolicy.isAutomationPermitted("com.phonepe.app", forcedAllowlist))
        assertFalse(ScreenControlPolicy.isAutomationPermitted("net.one97.paytm", forcedAllowlist))
        assertFalse(ScreenControlPolicy.isAutomationPermitted("com.google.android.apps.authenticator2", forcedAllowlist))
        assertFalse(ScreenControlPolicy.isAutomationPermitted("com.x8bit.bitwarden", forcedAllowlist))
        assertFalse(ScreenControlPolicy.isAutomationPermitted("com.onepassword.android", forcedAllowlist))
        assertFalse(ScreenControlPolicy.isAutomationPermitted("com.sbi.lotusintouch", forcedAllowlist))
        assertTrue(ScreenControlPolicy.isAutomationPermitted("com.whatsapp", forcedAllowlist))
    }

    @Test
    fun `addToAllowlist rejects blocked apps`() {
        val gpayAdd = ScreenControlPolicy.addToAllowlist(emptySet(), "com.google.android.apps.nbu.paisa.user")
        assertTrue(gpayAdd.isFailure)

        val whatsappAdd = ScreenControlPolicy.addToAllowlist(emptySet(), "com.whatsapp")
        assertTrue(whatsappAdd.isSuccess)
        assertTrue("com.whatsapp" in whatsappAdd.getOrThrow())
    }
}
