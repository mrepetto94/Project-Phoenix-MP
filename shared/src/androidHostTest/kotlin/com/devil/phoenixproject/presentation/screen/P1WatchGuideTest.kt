package com.devil.phoenixproject.presentation.screen

import org.junit.Test
import kotlin.test.assertEquals

class P1WatchGuideTest {
    private val online = mapOf("paired" to "1", "installed" to "1", "reachable" to "1")

    @Test fun phoneCheckTakesPriorityOverCrownInstructions() {
        assertEquals(P1WatchGuide.PhoneCheck, watchGuide(armed = false, status = online))
    }

    @Test fun crownGuidanceRequiresAReachablePairedWatch() {
        assertEquals(P1WatchGuide.Native, watchGuide(true, online))
        assertEquals(P1WatchGuide.OpenWatch, watchGuide(true, online + ("reachable" to "0")))
        assertEquals(P1WatchGuide.OpenWatch, watchGuide(true, online - "paired"))
        assertEquals(P1WatchGuide.LiveActivity, watchGuide(true, online - "installed"))
    }
}
