package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.firebase.configureAppCheck
import com.example.ui.ChatScreen
import com.example.ui.ChatViewModel
import com.example.ui.theme.LuminaChatTheme

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(this, intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before rendering UI or ViewModels.
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        setContent {
            val chatViewModel: ChatViewModel = viewModel()
            val uiState by chatViewModel.uiState.collectAsStateWithLifecycle()
            val isDark = uiState.darkThemeOverride ?: isSystemInDarkTheme()

            LuminaChatTheme(darkTheme = isDark) {
                ChatScreen(
                    uiState = uiState,
                    starterPrompts = chatViewModel.starterPrompts,
                    onInputChanged = chatViewModel::onInputChanged,
                    onSend = chatViewModel::sendMessage,
                    onStopGenerating = chatViewModel::stopGenerating,
                    onRegenerate = chatViewModel::regenerateLastResponse,
                    onNewChat = chatViewModel::startNewChat,
                    onSelectConversation = chatViewModel::selectConversation,
                    onDeleteConversation = chatViewModel::deleteConversation,
                    onModelSelected = chatViewModel::onModelSelected,
                    onPersonaSelected = chatViewModel::onPersonaSelected,
                    onAttachImageUri = chatViewModel::attachImageFromUri,
                    onClearAttachment = chatViewModel::clearAttachment,
                    onDismissError = chatViewModel::dismissError,
                    onCycleTheme = chatViewModel::cycleThemeOverride
                )
            }
        }
    }
}
