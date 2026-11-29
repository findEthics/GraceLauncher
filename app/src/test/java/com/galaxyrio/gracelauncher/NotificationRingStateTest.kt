package com.galaxyrio.gracelauncher

import android.app.NotificationManager
import android.view.Display
import com.galaxyrio.gracelauncher.ring.*
import org.junit.Assert.*
import org.junit.Test

class NotificationRingStateTest {
    private fun render(enabled: Boolean = true, notif: Boolean = true, a11y: Boolean = true, has: Boolean = true,
                       interactive: Boolean = false, display: Int = Display.STATE_DOZE) =
        ringShouldRender(enabled, notif, a11y, has, interactive, display)

    @Test fun rendersOnlyInNativeDozeWhenEverythingIsGranted() {
        assertTrue(render()); assertTrue(render(display = Display.STATE_DOZE_SUSPEND))
    }

    @Test fun neverRendersAwakeOffOrUnknown() {
        assertFalse(render(display = Display.STATE_ON)); assertFalse(render(display = Display.STATE_OFF))
        assertFalse(render(display = Display.STATE_UNKNOWN)); assertFalse(render(display = Display.STATE_ON_SUSPEND))
        assertFalse(render(interactive = true))
    }

    @Test fun anyMissingGateBlocks() {
        assertFalse(render(enabled = false)); assertFalse(render(notif = false)); assertFalse(render(a11y = false)); assertFalse(render(has = false))
    }

    @Test fun breathingPulsesOverTwoSecondsAndSteadyDoesNot() {
        val low = ringAlpha(RingMode.Breathing, true, 0); val high = ringAlpha(RingMode.Breathing, true, 1000)
        assertTrue(low < high); assertEquals(low, ringAlpha(RingMode.Breathing, true, 2000), 0.001f)
        assertTrue(low > 0f && high <= 1f)
        assertEquals(1f, ringAlpha(RingMode.Steady, true, 1000), 0f)
        assertEquals(1f, ringAlpha(RingMode.Breathing, false, 1000), 0f)
        assertTrue(ringAnimates(RingMode.Breathing, true)); assertFalse(ringAnimates(RingMode.Breathing, false)); assertFalse(ringAnimates(RingMode.Steady, true))
    }

    @Test fun storedModeFallsBackToBreathing() {
        assertEquals(RingMode.Breathing, RingMode.fromStored(null)); assertEquals(RingMode.Breathing, RingMode.fromStored("junk"))
        assertEquals(RingMode.Steady, RingMode.fromStored("Steady"))
    }

    // ---- eligibility
    private fun meta(key: String, user: String = "me", pkg: String = "a", group: String? = "g", summary: Boolean = false,
                     ongoing: Boolean = false, media: Boolean = false, secret: Boolean = false) =
        RingNotificationMeta(key, user, pkg, group, summary, ongoing, media, secret)
    private fun eligible(vararg m: RingNotificationMeta<String>, ranking: (String) -> Boolean = { true }, profile: (String) -> Boolean = { true }) =
        ringHasEligible(m.toList(), ranking, profile)

    @Test fun ordinaryNotificationQualifiesEvenWithoutText() { assertTrue(eligible(meta("1"))); assertFalse(eligible()) }

    @Test fun ongoingMediaSecretAreExcluded() {
        assertFalse(eligible(meta("1", ongoing = true))); assertFalse(eligible(meta("1", media = true))); assertFalse(eligible(meta("1", secret = true)))
        assertTrue(eligible(meta("1", ongoing = true), meta("2")))
    }

    @Test fun rankingAndProfileFailClosed() {
        assertFalse(eligible(meta("1"), ranking = { false })); assertFalse(eligible(meta("1", user = "work"), profile = { it == "me" }))
        assertTrue(eligible(meta("1", user = "work"), meta("2"), profile = { it == "me" }))
    }

    @Test fun summaryOnlyCountsWithoutEligibleChild() {
        val summary = meta("s", summary = true)
        assertTrue(eligible(summary)) // a lone summary is still an ordinary notification
        assertTrue(eligible(summary, meta("c")))
        assertTrue(eligible(summary, meta("c", ongoing = true))) // child ineligible: the summary alone still counts
        // child in another package/user/group does not hide the summary but also does not qualify it away
        assertTrue(eligible(summary, meta("c", pkg = "b"), ranking = { it == "s" }))
        assertTrue(eligible(summary, meta("c", user = "x"), ranking = { it == "s" }))
    }

    @Test fun suppressedSummaryWithEligibleChildStillQualifiesViaChild() {
        assertFalse(eligible(meta("s", summary = true), meta("c"), ranking = { false }))
        assertTrue(eligible(meta("s", summary = true), meta("c"), ranking = { it == "c" }))
    }

    @Test fun rankingPolicyHonoursSuspensionBlockingAndAmbientSuppression() {
        assertTrue(ringRankingAllowed(NotificationManager.IMPORTANCE_LOW, false, 0))
        assertFalse(ringRankingAllowed(NotificationManager.IMPORTANCE_NONE, false, 0))
        assertFalse(ringRankingAllowed(NotificationManager.IMPORTANCE_DEFAULT, true, 0))
        assertFalse(ringRankingAllowed(NotificationManager.IMPORTANCE_DEFAULT, false, NotificationManager.Policy.SUPPRESSED_EFFECT_AMBIENT))
        assertFalse(ringRankingAllowed(NotificationManager.IMPORTANCE_DEFAULT, false, NotificationManager.Policy.SUPPRESSED_EFFECT_AMBIENT or NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK))
        assertTrue(ringRankingAllowed(NotificationManager.IMPORTANCE_DEFAULT, false, NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK))
    }

    @Test fun renderInputsRepaintOnlyOnActualChange() {
        var repaints = 0
        class Inputs { var color by repaintOnChange(0xFFFFFFFF.toInt()) { repaints++ } }
        val inputs = Inputs()
        inputs.color = 0xFF112233.toInt(); assertEquals(1, repaints) // steady mode has no frame loop to pick this up
        inputs.color = 0xFF112233.toInt(); assertEquals(1, repaints)
        inputs.color = 0xFF445566.toInt(); assertEquals(2, repaints)
        assertEquals(0xFF445566.toInt(), inputs.color)
    }
}
