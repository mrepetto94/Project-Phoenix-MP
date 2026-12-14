package com.devil.phoenixproject.presentation.screen

import org.junit.Test
import kotlin.test.*

class P1PhoneLinkTest {
    private val state = P1DailyState(P1Turn("2026-12-14", "Free", 60), P1Turn("2026-12-14", "Free", 90))
    private var foreground = true
    private val sent = mutableListOf<String>()
    private val link = P1PhoneLink(state, object : P1PhoneIO {
        override fun open(link: P1PhoneLink) {}
        override fun release(link: P1PhoneLink) {}
        override fun command(link: P1PhoneLink, action: String, revision: String, value: String) {
            sent += action + value
        }
    }) { foreground }

    @Test fun onlyCurrentIdleScreenCanStart() {
        link.open()
        for (mode in listOf("Standard", "Eccentric", "Chain", "Speed")) {
            link.report(mapOf("revision" to mode, "linked" to "1", "idle" to "1",
                "mode" to mode, "kg" to "75", "apply" to "1", "play" to "1"))
            assertEquals(mode, state.load?.mode?.name)
            link.issue("play", "old", "$mode|75")
            state.menu = true
            link.issue("play", mode, "$mode|75")
            state.menu = false
            link.issue("apply", mode, "$mode|75")
            link.issue("play", mode, "$mode|75")
            foreground = false
            link.issue("play", mode, "$mode|75")
            link.issue("stop")
            foreground = true
            assertEquals(listOf("apply$mode|75", "play$mode|75", "stop"), sent)
            sent.clear()
        }
        link.close()
        link.issue("play", "Speed", "Speed|75")
        assertTrue(sent.isEmpty())
    }

    @Test fun provisionalRepetitionsRequireReview() {
        link.open()
        val data = mapOf("count" to "8", "provisional" to "1", "mode" to "Chain", "kg" to "40", "end" to "900")
        assertTrue(link.review(data))
        assertEquals(false, state.review?.observed?.valid)
        assertEquals(0, state.owner.index)
        link.close()
        assertFalse(link.review(data))
    }
}
