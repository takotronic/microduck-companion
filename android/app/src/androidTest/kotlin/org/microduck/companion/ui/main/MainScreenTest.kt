package org.microduck.companion.ui.main

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** UI instrumentation test verifying visible status change on the real Pixel device. */
class MainScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  @Before
  fun setup() {
    composeTestRule.setContent { MainScreen(listOf("Microduck")) }
  }

  @Test
  fun clickingStatusButton_updatesVisibleStatus() {
    composeTestRule.onNodeWithTag("settings_button").performClick()
    composeTestRule.onNodeWithTag("acc_diag_header").performScrollTo().performClick()

    composeTestRule
      .onNodeWithTag("status_text")
      .performScrollTo()
      .assertTextEquals("Status: Bereit (Diagnose, Motoren in Ruhe)")

    composeTestRule.onNodeWithTag("status_toggle_button").performScrollTo().performClick()

    composeTestRule
      .onNodeWithTag("status_text")
      .performScrollTo()
      .assertTextEquals("Status: Lokal geprüft (Klick #1)")
  }
}
