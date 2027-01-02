package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import com.sysadmindoc.callshield.ui.theme.CatGreen
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Home's level buttons and weekly counts on a small phone with the font size at 200%: every label shows in full. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "pt-rBR-w320dp-h640dp")
class LargeTextHomeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `no level or count is cut off`() {
        val count = context.getString(R.string.dashboard_stat_today)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                CallShieldTheme {
                    Column {
                        ProtectionLevels(BlockingProfiles.Profile.PERSONAL, onSelect = {})
                        StatCard(Modifier.width(96.dp), count, 12, Icons.Default.Call, CatGreen)
                    }
                }
            }
        }

        for (label in BlockingProfiles.Profile.entries.map { context.getString(it.labelRes) } + count) {
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNode(hasText(label), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            // Not hasVisualOverflow: for centered text it compares with the room there was, not with the label.
            val layout = layouts.single()
            assertFalse("$label is cut off", layout.didOverflowHeight)
            assertTrue("$label has a word that's cut off", layout.size.width >= layout.multiParagraph.minIntrinsicWidth.toInt())
        }
    }
}
