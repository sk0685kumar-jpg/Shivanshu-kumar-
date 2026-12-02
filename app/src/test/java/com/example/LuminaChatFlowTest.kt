package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.data.AssistantPersona
import com.example.data.ChatGenerationState
import com.example.data.ChatMessage
import com.example.data.ChatRepository
import com.example.data.GeminiChatRepository
import com.example.data.GeminiModelOption
import com.example.data.MessageRole
import com.example.firebase.configureAppCheck
import com.example.ui.ChatScreen
import com.example.ui.ChatViewModel
import com.example.ui.theme.LuminaChatTheme
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LuminaChatFlowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class ScriptedChatRepository(
        private val streamHandler: suspend (
            history: List<ChatMessage>,
            prompt: String,
            model: GeminiModelOption,
            persona: AssistantPersona
        ) -> List<String>
    ) : ChatRepository {
        val recordedHistories = mutableListOf<List<ChatMessage>>()
        val recordedPrompts = mutableListOf<String>()

        override fun streamReply(
            history: List<ChatMessage>,
            userPrompt: String,
            attachmentBitmap: Bitmap?,
            modelOption: GeminiModelOption,
            persona: AssistantPersona
        ): Flow<String> = flow {
            recordedHistories.add(history)
            recordedPrompts.add(userPrompt)
            val chunks = streamHandler(history, userPrompt, modelOption, persona)
            for (chunk in chunks) {
                delay(50)
                emit(chunk)
            }
        }

        override suspend fun generateReply(
            history: List<ChatMessage>,
            userPrompt: String,
            attachmentBitmap: Bitmap?,
            modelOption: GeminiModelOption,
            persona: AssistantPersona
        ): String? = streamHandler(history, userPrompt, modelOption, persona).joinToString("")
    }

    @Test
    fun `configureAppCheck persists debug secret synchronously when launch intent provides token`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launchIntent = Intent().putExtra("FIREBASE_APPCHECK_DEBUG_TOKEN", "test-debug-token-123")

        configureAppCheck(context, launchIntent)

        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val prefs = context.getSharedPreferences(
            "com.google.firebase.appcheck.debug.store.$persistenceKey",
            Context.MODE_PRIVATE
        )
        assertEquals(
            "test-debug-token-123",
            prefs.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null)
        )
    }

    @Test
    fun `sanitizeHistoryForSdk drops failed turns and unpaired trailing user messages`() {
        val raw = listOf(
            ChatMessage(role = MessageRole.USER, text = "Hello"),
            ChatMessage(role = MessageRole.ASSISTANT, text = "Timed out", isError = true),
            ChatMessage(role = MessageRole.USER, text = "Explain gravity"),
            ChatMessage(role = MessageRole.ASSISTANT, text = "Gravity pulls masses together."),
            ChatMessage(role = MessageRole.USER, text = "Pending prompt")
        )

        val sanitized = GeminiChatRepository.sanitizeHistoryForSdk(raw)

        assertEquals(2, sanitized.size)
        assertEquals(MessageRole.USER, sanitized[0].role)
        assertEquals("Explain gravity", sanitized[0].text)
        assertEquals(MessageRole.ASSISTANT, sanitized[1].role)
        assertEquals("Gravity pulls masses together.", sanitized[1].text)
    }

    @Test
    fun `complete message to response flow works in English and Hindi with conversation history`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ScriptedChatRepository { _, prompt, _, _ ->
            if (prompt.contains("photosynthesis", ignoreCase = true)) {
                listOf("Photosynthesis ", "converts sunlight into chemical energy.")
            } else {
                listOf("प्रकाश संश्लेषण ", "पौधों में ऊर्जा बनाने की प्रक्रिया है।")
            }
        }
        val viewModel = ChatViewModel(app, repo, networkCheckOverride = { true })

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            LuminaChatTheme {
                ChatScreen(
                    uiState = uiState,
                    starterPrompts = viewModel.starterPrompts,
                    onInputChanged = viewModel::onInputChanged,
                    onSend = viewModel::sendMessage,
                    onStopGenerating = viewModel::stopGenerating,
                    onRegenerate = viewModel::regenerateLastResponse,
                    onNewChat = viewModel::startNewChat,
                    onSelectConversation = viewModel::selectConversation,
                    onDeleteConversation = viewModel::deleteConversation,
                    onModelSelected = viewModel::onModelSelected,
                    onPersonaSelected = viewModel::onPersonaSelected,
                    onAttachImageUri = viewModel::attachImageFromUri,
                    onClearAttachment = viewModel::clearAttachment,
                    onDismissError = viewModel::dismissError,
                    onCycleTheme = viewModel::cycleThemeOverride
                )
            }
        }

        // Turn 1: English question
        composeRule.onNodeWithTag("message_input_field").performTextInput("What is photosynthesis?")
        composeRule.onNodeWithTag("send_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.shadowMainLooper().runToEndOfTasks()
            viewModel.uiState.value.generationState is ChatGenerationState.Idle &&
                viewModel.uiState.value.activeConversation.messages.size == 2 &&
                !viewModel.uiState.value.activeConversation.messages.last().isStreaming
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("What is photosynthesis?").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Photosynthesis converts sunlight into chemical energy.")
            .assertIsDisplayed()

        // Turn 2: Follow-up in Hindi preserves previous conversation history
        composeRule.onNodeWithTag("message_input_field").performTextInput("इसे हिन्दी में समझाएं")
        composeRule.onNodeWithTag("send_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.shadowMainLooper().runToEndOfTasks()
            viewModel.uiState.value.generationState is ChatGenerationState.Idle &&
                repo.recordedPrompts.size == 2 &&
                !viewModel.uiState.value.activeConversation.messages.last().isStreaming
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("इसे हिन्दी में समझाएं").assertIsDisplayed()
        composeRule.onNodeWithText("प्रकाश संश्लेषण पौधों में ऊर्जा बनाने की प्रक्रिया है।")
            .assertIsDisplayed()
        assertEquals(2, repo.recordedHistories[1].size)
        assertEquals("What is photosynthesis?", repo.recordedHistories[1][0].text)
    }

    @Test
    fun `error clears thinking indicator shows inline retry and recovers on retry`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var attempts = 0
        val repo = ScriptedChatRepository { _, _, _, _ ->
            attempts++
            if (attempts == 1) {
                throw IllegalStateException("Temporary network glitch")
            }
            listOf("2 + 2 equals 4.")
        }
        val viewModel = ChatViewModel(app, repo, networkCheckOverride = { true })

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            LuminaChatTheme {
                ChatScreen(
                    uiState = uiState,
                    starterPrompts = viewModel.starterPrompts,
                    onInputChanged = viewModel::onInputChanged,
                    onSend = viewModel::sendMessage,
                    onStopGenerating = viewModel::stopGenerating,
                    onRegenerate = viewModel::regenerateLastResponse,
                    onNewChat = viewModel::startNewChat,
                    onSelectConversation = viewModel::selectConversation,
                    onDeleteConversation = viewModel::deleteConversation,
                    onModelSelected = viewModel::onModelSelected,
                    onPersonaSelected = viewModel::onPersonaSelected,
                    onAttachImageUri = viewModel::attachImageFromUri,
                    onClearAttachment = viewModel::clearAttachment,
                    onDismissError = viewModel::dismissError,
                    onCycleTheme = viewModel::cycleThemeOverride
                )
            }
        }

        composeRule.onNodeWithTag("message_input_field").performTextInput("What is 2 + 2?")
        composeRule.onNodeWithTag("send_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.shadowMainLooper().runToEndOfTasks()
            viewModel.uiState.value.generationState is ChatGenerationState.Error
        }
        composeRule.waitForIdle()

        val failedMsg = viewModel.uiState.value.activeConversation.messages.last()
        assertFalse(failedMsg.isStreaming)
        assertTrue(failedMsg.isError)
        composeRule.onNodeWithTag("assistant_error_card").assertIsDisplayed()
        composeRule.onNodeWithTag("inline_retry_button").assertIsDisplayed()

        // Tap inline Retry and verify real response appears
        composeRule.onNodeWithTag("inline_retry_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.shadowMainLooper().runToEndOfTasks()
            viewModel.uiState.value.generationState is ChatGenerationState.Idle &&
                !viewModel.uiState.value.activeConversation.messages.last().isStreaming
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("2 + 2 equals 4.").assertIsDisplayed()
    }
}
