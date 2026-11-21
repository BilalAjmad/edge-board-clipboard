package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.ui.AuthScreen
import com.example.ui.theme.MyApplicationTheme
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
    fun authScreen_rendersGoogleSignInButtonAndFeatureHighlights() {
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = AppThemeMode.LIGHT) {
                AuthScreen(
                    skipAutoSignIn = true,
                    onAuthSuccess = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("google_sign_in_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Sign in with Google").assertIsDisplayed()
        composeTestRule.onNodeWithText("Floating Edge Panel").assertIsDisplayed()
    }

    @Test
    fun settingsPanel_rendersGoogleSignInButtonAndSmartModeSwitchWhenSignedOut() {
        val app = ApplicationProvider.getApplicationContext<ClipApplication>()
        composeTestRule.setContent {
            MyApplicationTheme(themeMode = AppThemeMode.LIGHT) {
                SettingsPanel(
                    prefs = app.prefsManager,
                    syncManager = app.syncManager,
                    onDismiss = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Account & Local Storage").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_account_status").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_sign_in_button")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("smart_tools_switch")
            .performScrollTo()
            .assertIsDisplayed()
    }
}
