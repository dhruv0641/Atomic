package com.friday.assistant.tools

import com.friday.assistant.tools.core.ActivityLaunchHelper
import com.friday.assistant.tools.core.LaunchStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityLaunchHelperTest {

    @Test
    fun `missing target reports MISSING_APP regardless of foreground state`() {
        assertEquals(
            LaunchStatus.MISSING_APP,
            ActivityLaunchHelper.decideLaunchPolicy(
                isAppForeground = true,
                canDrawOverlays = true,
                canResolve = false
            )
        )
    }

    @Test
    fun `background launch without overlay exemption reports BLOCKED_BY_OS instead of false success`() {
        assertEquals(
            LaunchStatus.BLOCKED_BY_OS,
            ActivityLaunchHelper.decideLaunchPolicy(
                isAppForeground = false,
                canDrawOverlays = false,
                canResolve = true
            )
        )
    }

    @Test
    fun `foreground or overlay-exempt launches are permitted to dispatch`() {
        assertEquals(
            LaunchStatus.DISPATCHED,
            ActivityLaunchHelper.decideLaunchPolicy(
                isAppForeground = true,
                canDrawOverlays = false,
                canResolve = true
            )
        )
        assertEquals(
            LaunchStatus.DISPATCHED,
            ActivityLaunchHelper.decideLaunchPolicy(
                isAppForeground = false,
                canDrawOverlays = true,
                canResolve = true
            )
        )
    }
}
