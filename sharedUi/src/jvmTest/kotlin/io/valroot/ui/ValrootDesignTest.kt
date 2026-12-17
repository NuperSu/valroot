package io.valroot.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.ui.model.ModelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ValrootDesignTest {
    @Test fun appearanceKeysAndBrandIdentityRemainCompatible() {
        assertEquals(listOf("system", "light", "dark"), AppearanceTheme.entries.map { it.key })
        AppearanceTheme.entries.forEach { assertEquals(it, AppearanceTheme.fromKey(it.key)) }
        assertEquals(AppearanceTheme.DARK, AppearanceTheme.fromKey("unknown"))
        assertEquals(Color(0xFF38DC5B), ValrootBrand.green)
        assertEquals(Color(0xFF080809), ValrootBrand.startupBlack)
        assertEquals(ValrootBrand.green, valrootPalette(dark = true).scheme.primary)
        assertNotEquals(ValrootBrand.green, valrootPalette(dark = false).scheme.primary)
        assertEquals("tnum", ValrootType.balance.fontFeatureSettings)
        assertEquals("tnum", ValrootType.numeric.fontFeatureSettings)
    }

    @Test fun textAndFocusContrastHoldsOnEveryRegularSurface() {
        for (dark in listOf(true, false)) {
            val palette = valrootPalette(dark)
            val scheme = palette.scheme
            val surfaces =
                listOf(
                    scheme.background,
                    scheme.surface,
                    scheme.surfaceVariant,
                    scheme.surfaceContainerLowest,
                    scheme.surfaceContainerLow,
                    scheme.surfaceContainer,
                    scheme.surfaceContainerHigh,
                    scheme.surfaceContainerHighest,
                    palette.selectedSurface,
                )
            for (surface in surfaces) {
                val channels = listOf(surface.red, surface.green, surface.blue)
                assertTrue(channels.max() - channels.min() < .04f, "Large surfaces stay neutral, dark=$dark: $surface")
                for ((role, ink) in listOf(
                    "foreground" to scheme.onSurface,
                    "supporting text" to scheme.onSurfaceVariant,
                    "muted text" to palette.mutedText,
                    "action/selection/focus" to scheme.primary,
                    "positive" to palette.positive,
                    "negative" to palette.negative,
                    "warning" to palette.warning,
                    "information" to palette.information,
                )) {
                    assertContrast(4.5f, ink, surface, "$role, dark=$dark")
                }
                assertContrast(3f, scheme.outline, surface, "enabled input outline, dark=$dark")
            }
            assertContrast(4.5f, scheme.onPrimary, scheme.primary, "filled primary control")
            assertContrast(4.5f, scheme.onPrimaryContainer, palette.selectedSurface, "selected label")
            assertContrast(4.5f, palette.warning, palette.warningSurface, "warning notice")
            assertContrast(4.5f, scheme.onTertiaryContainer, scheme.tertiaryContainer, "information notice")
            assertContrast(4.5f, scheme.onErrorContainer, scheme.errorContainer, "error notice")
            assertContrast(4.5f, scheme.inverseOnSurface, scheme.inverseSurface, "notification text")
            assertNotEquals(scheme.primary, palette.positive, "financial gain is not the action token")
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun productAndStandaloneShellResolveTheSameRolesInBothModes() =
        runDesktopComposeUiTest(width = 320, height = 640) {
            val recorded = mutableListOf<Pair<Color, Color>>()
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    val colors = MaterialTheme.colorScheme.background to MaterialTheme.colorScheme.primary
                    SideEffect { recorded += colors }
                }
                ModelTheme(dark = true) {
                    val colors = MaterialTheme.colorScheme.background to MaterialTheme.colorScheme.primary
                    SideEffect { recorded += colors }
                }
                ValrootTheme(AppearanceTheme.LIGHT) {
                    val colors = MaterialTheme.colorScheme.background to MaterialTheme.colorScheme.primary
                    SideEffect { recorded += colors }
                }
                ModelTheme(dark = false) {
                    val colors = MaterialTheme.colorScheme.background to MaterialTheme.colorScheme.primary
                    SideEffect { recorded += colors }
                }
            }
            runOnIdle {
                assertEquals(4, recorded.size)
                assertEquals(Color.Black to ValrootBrand.green, recorded[0])
                assertEquals(recorded[0], recorded[1])
                assertEquals(recorded[2], recorded[3])
                assertNotEquals(recorded[0], recorded[2])
            }
        }

    private fun assertContrast(
        minimum: Float,
        first: Color,
        second: Color,
        role: String,
    ) {
        val a = first.luminance()
        val b = second.luminance()
        val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
        assertTrue(ratio >= minimum, "$role: $ratio below $minimum ($first on $second)")
    }
}
