package com.ignacio.cofre.design

import android.view.KeyEvent
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Menus, sheets and the picker on a short landscape window, where long lists used to clip. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w800dp-h360dp-land")
class PopupTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var view: View

    private fun content(body: @Composable () -> Unit) = rule.setContent {
        view = LocalView.current
        CofreTheme(reduceMotion = true) { ControllerHost { body() } }
    }

    private fun press(keyCode: Int) {
        rule.runOnUiThread {
            view.rootView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            view.rootView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        rule.waitForIdle()
    }

    private fun menuItem(text: String) = hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    private val options = (0 until 40).map { "o$it" to "Option $it" }

    // Pure geometry and labels

    @Test
    fun menuOpensBelowUnlessAboveHasMoreRoom() {
        // Plenty of room below.
        assertEquals(MenuPlacement(above = false, maxHeight = 696), menuPlacement(100, 200, 0, 900, 400, 150, 4))
        // Anchor near the bottom: short below, roomier above, so it flips.
        assertEquals(MenuPlacement(above = true, maxHeight = 596), menuPlacement(600, 700, 0, 900, 400, 150, 4))
        // A short list that fits below stays below even when above is bigger.
        assertEquals(false, menuPlacement(600, 700, 0, 900, 150, 150, 4).above)
        // Never shorter than the minimum, even with no room either side.
        assertEquals(150, menuPlacement(10, 890, 0, 900, 400, 150, 4).maxHeight)
    }

    @Test
    fun selectLabelFallsBackSensibly() {
        val opts = listOf("a" to "Alpha")
        assertEquals("Alpha", selectLabel("a", opts, null))
        assertEquals("Pick one", selectLabel("x", opts, "Pick one"))
        assertEquals("26.2.0.93", selectLabel("26.2.0.93", emptyList(), null))
        assertEquals("—", selectLabel("", opts, null))
        assertEquals("—", selectLabel(3, listOf(1 to "One"), null))
    }

    @Test
    fun sheetMarginShrinksOnShortWindows() {
        assertEquals(8.dp, sheetMargin(360.dp))
        assertEquals(24.dp, sheetMargin(640.dp))
    }

    @Test
    fun pickerFiltersAndCountsSectionHeaders() {
        val list = listOf(
            PickerOption("a", "Alpha", section = "New"),
            PickerOption("b", "Beta", badge = "Recommended", section = "New"),
            PickerOption("c", "Gamma", subtitle = "old build", section = "Old"),
        )
        assertEquals(listOf("b"), filterPickerOptions(list, "recommend").map { it.id })
        assertEquals(listOf("c"), filterPickerOptions(list, " OLD ").map { it.id })
        assertEquals(list, filterPickerOptions(list, ""))
        // Header "New", a, b, header "Old", c.
        assertEquals(1, pickerRowIndex(list, "a"))
        assertEquals(4, pickerRowIndex(list, "c"))
        assertEquals(-1, pickerRowIndex(list, "z"))
        assertEquals(-1, pickerRowIndex(list, null))
    }

    // Menu

    @Test
    fun longMenuOpensOnTheChoiceAndScrollsByTouch() {
        content { SelectButton("Build", "o30", {}, options, Modifier.testTag("select")) }
        rule.onNode(hasContentDescription("Build, Option 30")).performClick()
        rule.waitForIdle()
        rule.onNode(menuItem("Option 30")).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        rule.onNode(menuItem("Option 0")).assertIsNotDisplayed()
        val menu = rule.onNode(isRoot() and hasAnyDescendant(menuItem("Option 30")))
        repeat(4) { menu.performTouchInput { swipeDown(top + 10f, bottom - 10f) } }
        rule.waitForIdle()
        rule.onNode(menuItem("Option 0")).assertIsDisplayed()
    }

    @Test
    fun swipingFromARowScrollsWithoutPickingIt() {
        var picked by mutableStateOf("o30")
        content { SelectButton("Build", picked, { picked = it }, options) }
        rule.onNode(hasContentDescription("Build, Option 30")).performClick()
        rule.waitForIdle()
        rule.onNode(menuItem("Option 28")).performTouchInput { swipeDown(centerY, centerY + 200f) }
        rule.waitForIdle()
        assertEquals("o30", picked)
        rule.onNode(menuItem("Option 30")).assertExists()
    }

    @Test
    fun pickingFromALongMenuSelectsAndCloses() {
        var picked by mutableStateOf("o2")
        content { SelectButton("Build", picked, { picked = it }, options) }
        rule.onNode(hasContentDescription("Build, Option 2")).performClick()
        rule.onNode(menuItem("Option 5")).performClick()
        rule.waitForIdle()
        assertEquals("o5", picked)
        rule.onNode(menuItem("Option 5")).assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun menuGivesFocusBackToItsButton() {
        content { ScreenFocus { SelectButton("Build", "o20", {}, options) } }
        press(KeyEvent.KEYCODE_BUTTON_A)
        press(KeyEvent.KEYCODE_BUTTON_A)
        rule.onNode(menuItem("Option 20") and isFocused()).assertIsDisplayed()
        rule.onNode(menuItem("Option 20")).performKeyInput { pressKey(Key.ButtonB) }
        rule.waitForIdle()
        rule.onNode(menuItem("Option 20")).assertDoesNotExist()
        rule.onNode(hasContentDescription("Build, Option 20") and isFocused()).assertExists()
    }

    // Sheet

    @Test
    fun footerStaysOnScreenUnderATallBody() {
        content {
            BlockSheet({}, footer = { BlockButton("Save", {}, Modifier.testTag("save"), size = ButtonSize.Small) }) {
                Column { repeat(30) { i -> BlockButton("Item $i", {}, Modifier.testTag("item-$i")) } }
            }
        }
        rule.onNodeWithTag("save").assertIsDisplayed()
    }

    @Test
    fun scrollableSheetReachesItsLastRow() {
        content {
            BlockSheet({}, scrollable = true, footer = { BlockButton("Save", {}, Modifier.testTag("save"), size = ButtonSize.Small) }) {
                SheetHeader("Long", {})
                repeat(30) { i -> BlockButton("Item $i", {}, Modifier.testTag("item-$i")) }
            }
        }
        rule.onNodeWithTag("item-29").assertIsNotDisplayed().performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("save").assertIsDisplayed()
    }

    @Test
    fun scrimTapDismissesButPanelTapDoesNot() {
        var dismissed = 0
        content {
            BlockSheet({ dismissed++ }, hugsContent = true) {
                CofreText("Plain text", CofreTheme.type.body, Modifier.testTag("text"))
                BlockButton("Inside", {}, Modifier.testTag("inside"))
            }
        }
        rule.onNodeWithTag("text").performTouchInput { click() }
        rule.waitForIdle()
        assertEquals(0, dismissed)
        rule.onNode(isRoot() and hasAnyDescendant(hasTestTag("inside"))).performTouchInput { click(Offset(10f, 10f)) }
        rule.waitForIdle()
        assertEquals(1, dismissed)
    }

    // Picker

    private val builds = (0 until 60).map { i ->
        PickerOption("b$i", "Build $i", badge = if (i == 0) "Latest" else null, section = if (i < 10) "New" else "Older")
    }

    @Test
    fun pickerOpensOnTheSelectedOptionAndSelects() {
        var picked: PickerOption? = null
        var closed = false
        content { SearchablePickerSheet("Builds", builds, "b45", { picked = it }, { closed = true }) }
        rule.onNode(hasText("Build 45") and hasClickAction()).assertIsDisplayed()
        rule.onNode(hasText("Build 0") and hasClickAction()).assertDoesNotExist()
        rule.onNode(hasText("Build 46") and hasClickAction()).performClick()
        assertEquals("b46", picked?.id)
        rule.onNodeWithText("Close").performClick()
        assertTrue(closed)
    }

    @Test
    fun pickerSearchFiltersAndShowsEmptyText() {
        content { SearchablePickerSheet("Builds", builds, "b45", {}, {}) }
        rule.onNode(hasSetTextAction()).performTextInput("Build 7")
        rule.waitForIdle()
        rule.onNode(hasText("Build 7") and hasClickAction() and !hasSetTextAction()).assertIsDisplayed()
        rule.onNode(hasText("Build 45") and hasClickAction()).assertDoesNotExist()
        rule.onNode(hasSetTextAction()).performTextReplacement("zzz")
        rule.waitForIdle()
        rule.onNodeWithText("No matches").assertIsDisplayed()
    }

    @Test
    fun pickerErrorOffersRetry() {
        var retries = 0
        content { SearchablePickerSheet("Builds", emptyList(), null, {}, {}, error = "Offline", onRetry = { retries++ }) }
        rule.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
        rule.onNodeWithText("No matches").assertDoesNotExist()
    }

    @Test
    fun pickerShowsLoading() {
        content { SearchablePickerSheet("Builds", emptyList(), null, {}, {}, loading = true) }
        rule.onNodeWithText("Loading", ignoreCase = true).assertIsDisplayed()
        assertFalse(rule.onAllNodes(hasText("No matches")).fetchSemanticsNodes().isNotEmpty())
    }
}
