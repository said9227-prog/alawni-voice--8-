package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.command.ActionType
import com.example.command.ContextualTranscriptAccumulator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `app launches cleanly without model installed and navigates across core tabs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("ALAWNI VOICE", context.getString(R.string.app_name))

        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("ALAWNI VOICE")[0].assertIsDisplayed()
        composeRule.onNodeWithText("Model Not Installed").assertIsDisplayed()

        // Navigate to AI Model Manager and verify both Streaming & Standard variants + download button
        composeRule.onNodeWithTag("bottom_nav_models").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AI MODEL MANAGER").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_tiny_streaming").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_tiny_standard").assertIsDisplayed()
        composeRule.onNodeWithTag("model_manager_list")
            .performScrollToNode(hasTestTag("download_model_button"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("download_model_button").assertIsDisplayed()

        // Navigate to Command Manager & check Apps and Keyterms tabs
        composeRule.onNodeWithTag("bottom_nav_commands").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Command Manager").assertIsDisplayed()

        composeRule.onNodeWithTag("tab_installed_apps").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_installed_apps_input").assertIsDisplayed()

        composeRule.onNodeWithTag("tab_keyterms").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("keyterms_list")
            .performScrollToNode(hasTestTag("add_keyterm_input"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_keyterm_input").performTextInput("Open Spotify")
        composeRule.onNodeWithTag("add_keyterm_button").performClick()
        composeRule.waitForIdle()

        // Navigate to Voice Assistant
        composeRule.onNodeWithTag("bottom_nav_voice").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Voice Assistant").assertIsDisplayed()
    }

    @Test
    fun `command engine processes command offline and seeds keyterms into room`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<AlawniApplication>()
        app.settingsRepository.setSaveHistoryEnabled(true)
        app.commandEngine.ensureSeededKeyterms()
        val seededTerms = app.database.keytermDao().getEnabledTerms()
        assertTrue(seededTerms.contains("Camera"))
        assertTrue(seededTerms.contains("WhatsApp"))
        assertTrue(seededTerms.contains("Open Camera"))

        val result = app.commandEngine.processTranscript(
            recognizedText = "Open non_existent_app_xyz",
            confidence = 0.92f,
            recognitionTimeMs = 45L
        )
        assertFalse(result.success)
        assertEquals("Application not installed.", result.message)
    }

}
