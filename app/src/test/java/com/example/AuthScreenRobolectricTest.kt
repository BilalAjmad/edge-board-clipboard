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
    fun welcomeScreen_displaysSingleContinueButton_andPersistsOnboarding() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = (context.applicationContext as ClipApplication).prefsManager
        prefs.setHasContinued(false)

        var continued = false
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = AppThemeMode.LIGHT) {
                AuthScreen(
                    onContinue = {
                        prefs.setHasContinued(true)
                        continued = true
                    }
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("SideLine Clip AI").assertIsDisplayed()
        composeTestRule.onNodeWithTag("continue_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Continue").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_sign_in_button").assertDoesNotExist()
        composeTestRule.onNodeWithText("Continue with Google").assertDoesNotExist()
        composeTestRule.onNodeWithText("Continue as Guest").assertDoesNotExist()

        composeTestRule.onNodeWithTag("continue_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(continued)
        assertTrue(prefs.hasContinued.value)
        prefs.setHasContinued(false)
    }
}
