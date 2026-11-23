package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.ui.AuthScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthScreenRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun authScreen_displaysGoogleAndGuestDisclosures_andPersistsGuestModeSelection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = (context.applicationContext as ClipApplication).prefsManager
        prefs.setGuestModeAccepted(false)

        var guestChosen = false
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = AppThemeMode.LIGHT) {
                AuthScreen(
                    skipAutoSignIn = true,
                    onAuthSuccess = {},
                    onContinueGuest = {
                        prefs.setGuestModeAccepted(true)
                        guestChosen = true
                    }
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("SideLine Clip AI").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_sign_in_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_choice_disclosure").assertIsDisplayed()
        composeTestRule.onNodeWithText("Data collection + some ads").assertIsDisplayed()
        composeTestRule.onNodeWithTag("continue_guest_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("guest_choice_disclosure").assertIsDisplayed()
        composeTestRule.onNodeWithText("Only some ads").assertIsDisplayed()

        composeTestRule.onNodeWithTag("continue_guest_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(guestChosen)
        assertTrue(prefs.guestModeAccepted.value)
        prefs.setGuestModeAccepted(false)
    }
}
