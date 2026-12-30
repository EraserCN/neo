package com.neo.browser.ui

import com.google.gson.Gson
import com.neo.browser.data.BrowserSettings
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAppearanceTest {
    @Test fun olderProfilesKeepTheClassicLayoutAndOnlyMatrixGetsTheTint() {
        val previous = Gson().fromJson("""{"matrixThemeEnabled":true}""", BrowserSettings::class.java)
        assertTrue(HomeIconStyle(previous).tinted)
        assertFalse(HomeIconStyle(previous).round)
        assertFalse(previous.showHomeRabbit)
        assertFalse(HomeIconStyle(previous.copy(matrixThemeEnabled = false)).tinted)
        assertFalse(HomeIconStyle(previous.copy(matrixHomeIconTint = false)).tinted)
    }

    @Test fun homeOptionsRoundTripIndependentlyOfThePillAndTheme() {
        val gson = Gson()
        for (mask in 0..31) {
            val settings = BrowserSettings(
                showHomePillBadge = mask and 1 != 0,
                showHomeRabbit = mask and 2 != 0,
                roundSpeedDialIcons = mask and 4 != 0,
                matrixThemeEnabled = mask and 8 != 0,
                matrixHomeIconTint = mask and 16 != 0
            )
            val saved = gson.fromJson(gson.toJson(settings), BrowserSettings::class.java)
            assertEquals(settings, saved)
            assertEquals(mask and 24 == 24, HomeIconStyle(saved).tinted)
            assertEquals(mask and 4 != 0, HomeIconStyle(saved).round)
            assertEquals(mask and 10 == 10, saved.homeRabbitVisible)
        }
    }

    @Test fun rabbitChoiceSurvivesLeavingMatrixWithoutShowingOnTheNormalHomepage() {
        val enabled = BrowserSettings(showHomeRabbit = true, matrixThemeEnabled = true)
        val normal = enabled.copy(matrixThemeEnabled = false)
        assertTrue(enabled.homeRabbitVisible)
        assertFalse(normal.homeRabbitVisible)
        assertTrue(normal.copy(matrixThemeEnabled = true).homeRabbitVisible)
    }

    @Test fun matrixOverlayPreservesOpacityAndTonalDetailIncludingWhite() {
        val m = siteIconColorMatrix()
        fun channel(row: Int, gray: Float, alpha: Float): Float {
            val offset = row * 5
            return ((m[offset] + m[offset + 1] + m[offset + 2]) * gray +
                m[offset + 3] * alpha + m[offset + 4]).coerceIn(0f, 255f)
        }
        for (alpha in listOf(0f, 83f, 255f)) {
            var last = -1f
            for (value in 0..255) {
                val gray = value.toFloat()
                val green = channel(1, gray, alpha)
                assertTrue(green > last)
                assertTrue(green > channel(0, gray, alpha) && green > channel(2, gray, alpha))
                assertEquals(alpha, channel(3, gray, alpha), 0f)
                last = green
            }
        }
    }

    @Test fun whiteGlyphsGetABackingWithoutChangingOpaqueOrColorfulArtwork() {
        assertTrue(isWhiteGlyph(16, 16) { x, y -> if (x == y) -1 else 0 })
        assertFalse(isWhiteGlyph(16, 16) { _, _ -> 0 })
        assertFalse(isWhiteGlyph(16, 16) { _, _ -> -1 })
        assertFalse(isWhiteGlyph(16, 16) { x, _ -> if (x < 4) 0 else 0xFF0066FF.toInt() })
        assertFalse(isWhiteGlyph(16, 16) { x, _ -> if (x < 4) 0xFF000000.toInt() else -1 })
    }

    @Test fun addButtonOnlyMovesBelowTheGridForFullRowsInRoundMode() {
        val classic = HomeIconStyle()
        val round = HomeIconStyle(round = true)
        for (count in 0..16) {
            assertFalse(classic.separateAddButton(count))
            assertEquals(count % 4 == 0, round.separateAddButton(count))
        }
    }

    @Test fun rabbitRunsInBothDirectionsAndRestsOutsideThePill() {
        val random = Random(42)
        var start = 0.22f
        val directions = mutableSetOf<Boolean>()
        val poses = mutableSetOf<Int>()
        for (width in listOf(240f, 320f, 720f)) repeat(20) {
            val run = RabbitRun(start, width, random)
            directions.add(run.facingRight)
            var last = start
            for (ms in 0L until run.durationMs step 40) {
                run.advance(ms)
                assertTrue(run.position in 0f..1f)
                assertTrue(run.lift in 0f..1f)
                assertTrue(if (run.facingRight) run.position >= last else run.position <= last)
                last = run.position
                poses.add(run.pose)
            }
            run.advance(run.durationMs + 50L)
            assertFalse(run.position in 0.32f..0.68f)
            assertEquals(0f, run.lift, 0f)
            assertEquals(0, run.pose)
            start = run.position
        }
        assertEquals(setOf(true, false), directions)
        assertEquals(setOf(1, 2, 3), poses)
    }
}
