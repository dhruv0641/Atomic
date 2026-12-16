package com.friday.assistant

import com.friday.assistant.core.safety.ScreenControlPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FridayAppUnitTest {
    @Test
    fun `hard blocked packages include Google Pay and authenticators`() {
        assertTrue(ScreenControlPolicy.isHardBlocked("com.google.android.apps.nbu.paisa.user"))
        assertTrue(ScreenControlPolicy.isHardBlocked("com.google.android.apps.authenticator2"))
        assertFalse(ScreenControlPolicy.isHardBlocked("com.whatsapp"))
    }
}
