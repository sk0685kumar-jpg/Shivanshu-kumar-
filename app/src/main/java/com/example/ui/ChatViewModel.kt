package com.example.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.data.AssistantPersona
import com.example.data.ChatConversation
import com.example.data.ChatGenerationState
import com.example.data.ChatMessage
import com.example.data.ChatRepository
import com.example.data.GeminiChatRepository
import com.example.data.GeminiModelOption
import com.example.data.MessageRole
import com.example.data.StarterPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID

private const val TAG = "ChatViewModel"
private const val STREAM_TIMEOUT_MS = 45_000L
private const val FALLBACK_UNARY_TIMEOUT_MS = 30_000L
private const val MAX_IMAGE_DIMENSION_PX = 1024

data class ChatUiState(
    val conversations: List<ChatConversation> = listOf(ChatConversation()),
    val activeConversationId: String = conversations.first().id,
    val inputText: String = "",
    val pendingAttachment: Bitmap? = null,
    val generationState: ChatGenerationState = ChatGenerationState.Idle,
    val darkThemeOverride: Boolean? = null
) {
    val activeConversation: ChatConversation
        get() = conversations.firstOrNull { it.id == activeConversationId }
            ?: conversations.first()
}

class ChatViewModel internal constructor(
    application: Application,
    private val repository: ChatRepository,
    private val networkCheckOverride: (() -> Boolean)? = null
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application = application,
        repository = GeminiChatRepository(),
        networkCheckOverride = null
    )

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    val starterPrompts: List<StarterPrompt> = listOf(
        StarterPrompt(
            title = "Science & Math",
            subtitle = "Explain gravity & solve an equation",
            prompt = "Explain how gravity keeps planets in orbit, and solve step by step: 3x + 7 = 22."
        ),
        StarterPrompt(
            title = "Write clean Kotlin",
            subtitle = "Coroutine retry with backoff",
            prompt = "Write a clean Kotlin suspend function that retries an operation up to 3 times with exponential backoff."
        ),
        StarterPrompt(
            title = "हिन्दी में पूछें",
            subtitle = "सौर मंडल और सामान्य ज्ञान",
            prompt = "सरल हिन्दी में सौर मंडल के प्रमुख ग्रहों और पृथ्वी के बारे में 5 रोचक तथ्य बताएं।"
        ),
        StarterPrompt(
            title = "Daily Productivity",
            subtitle = "Draft a crisp update or plan",
            prompt = "Help me create a practical 5-step study and daily routine plan for learning effectively."
        )
    )

    private var activeGenerationJob: Job? = null

    fun onInputChanged(newText: String) {
        _uiState.update { it.copy(inputText = newText) }
    }

    fun onModelSelected(modelOption: GeminiModelOption) {
        updateActiveConversation { conv ->
            conv.copy(modelOption = modelOption)
        }
    }

    fun onPersonaSelected(persona: AssistantPersona) {
        updateActiveConversation { conv ->
            conv.copy(persona = persona)
        }
    }

    fun cycleThemeOverride() {
        _uiState.update { state ->
            val next = when (state.darkThemeOverride) {
                null -> true
                true -> false
                false -> null
            }
            state.copy(darkThemeOverride = next)
        }
    }

    fun attachImageFromUri(uri: Uri) {
        viewModelScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    decodeScaledBitmap(uri)
                }
                if (bitmap != null) {
                    _uiState.update { it.copy(pendingAttachment = bitmap) }
                } else {
                    _uiState.update {
                        it.copy(
                            generationState = ChatGenerationState.Error(
                                "Could not load the selected image."
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to decode attached image", e)
                _uiState.update {
                    it.copy(
                        generationState = ChatGenerationState.Error(
                            e.localizedMessage ?: "Failed to attach image."
                        )
                    )
                }
            }
        }
    }

    fun clearAttachment() {
        _uiState.update { it.copy(pendingAttachment = null) }
    }

    fun dismissError() {
        _uiState.update { state ->
            if (state.generationState is ChatGenerationState.Error) {
                state.copy(generationState = ChatGenerationState.Idle)
            } else {
                state
            }
        }
    }

    fun startNewChat() {
        if (activeGenerationJob?.isActive == true) {
            stopGenerating()
        }
        val current = _uiState.value.activeConversation
        if (current.messages.isEmpty()) {
            _uiState.update { it.copy(generationState = ChatGenerationState.Idle, pendingAttachment = null) }
            return
        }
        val fresh = ChatConversation(
            modelOption = current.modelOption,
            persona = current.persona
        )
        _uiState.update { state ->
            state.copy(
                conversations = listOf(fresh) + state.conversations,
                activeConversationId = fresh.id,
                inputText = "",
                pendingAttachment = null,
                generationState = ChatGenerationState.Idle
            )
        }
    }

    fun selectConversation(conversationId: String) {
        if (activeGenerationJob?.isActive == true) {
            stopGenerating()
        }
        _uiState.update { state ->
            if (state.conversations.any { it.id == conversationId }) {
                state.copy(
                    activeConversationId = conversationId,
                    generationState = ChatGenerationState.Idle,
                    pendingAttachment = null
                )
            } else {
                state
            }
        }
    }

    fun deleteConversation(conversationId: String) {
        if (conversationId == _uiState.value.activeConversationId && activeGenerationJob?.isActive == true) {
            stopGenerating()
        }
        _uiState.update { state ->
            val remaining = state.conversations.filterNot { it.id == conversationId }
            if (remaining.isEmpty()) {
                val fresh = ChatConversation()
                state.copy(
                    conversations = listOf(fresh),
                    activeConversationId = fresh.id,
                    generationState = ChatGenerationState.Idle
                )
            } else {
                val nextActiveId = if (state.activeConversationId == conversationId) {
                    remaining.first().id
                } else {
                    state.activeConversationId
                }
                state.copy(
                    conversations = remaining,
                    activeConversationId = nextActiveId,
                    generationState = ChatGenerationState.Idle
                )
            }
        }
    }

    fun sendMessage(promptOverride: String? = null) {
        if (activeGenerationJob?.isActive == true) return

        val stateSnapshot = _uiState.value
        val rawPrompt = (promptOverride ?: stateSnapshot.inputText).trim()
        val attachment = if (promptOverride == null) stateSnapshot.pendingAttachment else null

        if (rawPrompt.isEmpty() && attachment == null) return

        val conversation = stateSnapshot.activeConversation
        val historyBeforeTurn = conversation.messages
        val effectivePrompt = rawPrompt.ifEmpty { "Analyze this image." }

        val userMessage = ChatMessage(
            role = MessageRole.USER,
            text = effectivePrompt,
            attachmentBitmap = attachment
        )
        val assistantMessageId = UUID.randomUUID().toString()
        val placeholderAssistant = ChatMessage(
            id = assistantMessageId,
            role = MessageRole.ASSISTANT,
            text = "",
            isStreaming = true
        )

        val updatedTitle = if (conversation.messages.isEmpty()) {
            buildConversationTitle(effectivePrompt)
        } else {
            conversation.title
        }

        _uiState.update { currentState ->
            val updatedConversations = currentState.conversations.map { conv ->
                if (conv.id == conversation.id) {
                    conv.copy(
                        title = updatedTitle,
                        messages = conv.messages + userMessage + placeholderAssistant,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                } else {
                    conv
                }
            }
            currentState.copy(
                conversations = updatedConversations,
                inputText = if (promptOverride == null) "" else currentState.inputText,
                pendingAttachment = if (promptOverride == null) null else currentState.pendingAttachment,
                generationState = ChatGenerationState.Loading
            )
        }

        launchStreamingInference(
            conversationId = conversation.id,
            assistantMessageId = assistantMessageId,
            history = historyBeforeTurn,
            prompt = effectivePrompt,
            attachment = attachment,
            modelOption = conversation.modelOption,
            persona = conversation.persona
        )
    }

    fun stopGenerating() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        finalizeActiveStreamingMessage(removeIfEmpty = true)
        _uiState.update { it.copy(generationState = ChatGenerationState.Idle) }
    }

    fun regenerateLastResponse() {
        if (activeGenerationJob?.isActive == true) return
        val conversation = _uiState.value.activeConversation
        val lastUserIndex = conversation.messages.indexOfLast { it.role == MessageRole.USER }
        if (lastUserIndex == -1) return

        val lastUserMessage = conversation.messages[lastUserIndex]
        val historyBeforeTurn = conversation.messages.take(lastUserIndex)
        val assistantMessageId = UUID.randomUUID().toString()
        val placeholderAssistant = ChatMessage(
            id = assistantMessageId,
            role = MessageRole.ASSISTANT,
            text = "",
            isStreaming = true
        )

        _uiState.update { state ->
            val updatedConversations = state.conversations.map { conv ->
                if (conv.id == conversation.id) {
                    conv.copy(
                        messages = historyBeforeTurn + lastUserMessage + placeholderAssistant,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                } else {
                    conv
                }
            }
            state.copy(
                conversations = updatedConversations,
                generationState = ChatGenerationState.Loading
            )
        }

        launchStreamingInference(
            conversationId = conversation.id,
            assistantMessageId = assistantMessageId,
            history = historyBeforeTurn,
            prompt = lastUserMessage.text,
            attachment = lastUserMessage.attachmentBitmap,
            modelOption = conversation.modelOption,
            persona = conversation.persona
        )
    }

    private fun launchStreamingInference(
        conversationId: String,
        assistantMessageId: String,
        history: List<ChatMessage>,
        prompt: String,
        attachment: Bitmap?,
        modelOption: GeminiModelOption,
        persona: AssistantPersona
    ) {
        if (!hasInternetConnection()) {
            val noNetworkMsg = getApplication<Application>().getString(R.string.error_no_network)
            markAssistantMessageError(conversationId, assistantMessageId, noNetworkMsg)
            _uiState.update { it.copy(generationState = ChatGenerationState.Error(noNetworkMsg)) }
            return
        }

        activeGenerationJob = viewModelScope.launch {
            val accumulated = StringBuilder()
            try {
                try {
                    withTimeout(STREAM_TIMEOUT_MS) {
                        Log.d(TAG, "Starting Gemini stream with model=${modelOption.modelId}")
                        repository.streamReply(
                            history = history,
                            userPrompt = prompt,
                            attachmentBitmap = attachment,
                            modelOption = modelOption,
                            persona = persona
                        ).collect { chunkText ->
                            if (chunkText.isNotEmpty()) {
                                accumulated.append(chunkText)
                                val currentText = accumulated.toString()
                                updateAssistantMessage(
                                    conversationId = conversationId,
                                    messageId = assistantMessageId,
                                    text = currentText,
                                    isStreaming = true
                                )
                                _uiState.update {
                                    it.copy(generationState = ChatGenerationState.Streaming(assistantMessageId))
                                }
                            }
                        }
                    }
                } catch (timeout: TimeoutCancellationException) {
                    if (accumulated.isEmpty()) {
                        val fallbackModel = if (modelOption == GeminiModelOption.BALANCED) {
                            GeminiModelOption.FAST
                        } else {
                            modelOption
                        }
                        Log.w(
                            TAG,
                            "Streaming timed out before first token; retrying unary with ${fallbackModel.modelId}",
                            timeout
                        )
                        updateAssistantStatusNote(
                            conversationId = conversationId,
                            messageId = assistantMessageId,
                            statusNote = getApplication<Application>().getString(R.string.thinking_fallback)
                        )
                        val fallbackText = withTimeout(FALLBACK_UNARY_TIMEOUT_MS) {
                            repository.generateReply(
                                history = history,
                                userPrompt = prompt,
                                attachmentBitmap = attachment,
                                modelOption = fallbackModel,
                                persona = persona
                            )
                        }
                        if (!fallbackText.isNullOrBlank()) {
                            accumulated.append(fallbackText)
                        }
                    } else {
                        throw timeout
                    }
                }

                val finalText = accumulated.toString().trimEnd()
                if (finalText.isNotBlank()) {
                    updateAssistantMessage(
                        conversationId = conversationId,
                        messageId = assistantMessageId,
                        text = finalText,
                        isStreaming = false
                    )
                    _uiState.update { it.copy(generationState = ChatGenerationState.Idle) }
                } else {
                    val emptyMsg = getApplication<Application>().getString(R.string.error_empty_response)
                    markAssistantMessageError(conversationId, assistantMessageId, emptyMsg)
                    _uiState.update { it.copy(generationState = ChatGenerationState.Error(emptyMsg)) }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Gemini streaming timed out", e)
                val timeoutMsg = getApplication<Application>().getString(R.string.error_timeout)
                if (accumulated.isNotBlank()) {
                    updateAssistantMessage(
                        conversationId = conversationId,
                        messageId = assistantMessageId,
                        text = accumulated.toString(),
                        isStreaming = false
                    )
                } else {
                    markAssistantMessageError(conversationId, assistantMessageId, timeoutMsg)
                }
                _uiState.update { it.copy(generationState = ChatGenerationState.Error(timeoutMsg)) }
            } catch (e: CancellationException) {
                finalizeActiveStreamingMessage(removeIfEmpty = true)
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini streaming failed", e)
                val message = e.localizedMessage ?: "Failed to generate a reply. Please try again."
                if (accumulated.isNotBlank()) {
                    updateAssistantMessage(
                        conversationId = conversationId,
                        messageId = assistantMessageId,
                        text = accumulated.toString(),
                        isStreaming = false
                    )
                } else {
                    markAssistantMessageError(conversationId, assistantMessageId, message)
                }
                _uiState.update { it.copy(generationState = ChatGenerationState.Error(message)) }
            } finally {
                activeGenerationJob = null
            }
        }
    }

    private fun updateAssistantMessage(
        conversationId: String,
        messageId: String,
        text: String,
        isStreaming: Boolean
    ) {
        _uiState.update { state ->
            state.copy(
                conversations = state.conversations.map { conv ->
                    if (conv.id == conversationId) {
                        conv.copy(
                            messages = conv.messages.map { msg ->
                                if (msg.id == messageId) {
                                    msg.copy(
                                        text = text,
                                        isStreaming = isStreaming,
                                        isError = false,
                                        statusNote = null
                                    )
                                } else {
                                    msg
                                }
                            },
                            updatedAtMillis = System.currentTimeMillis()
                        )
                    } else {
                        conv
                    }
                }
            )
        }
    }

    private fun updateAssistantStatusNote(
        conversationId: String,
        messageId: String,
        statusNote: String?
    ) {
        _uiState.update { state ->
            state.copy(
                conversations = state.conversations.map { conv ->
                    if (conv.id == conversationId) {
                        conv.copy(
                            messages = conv.messages.map { msg ->
                                if (msg.id == messageId) {
                                    msg.copy(statusNote = statusNote)
                                } else {
                                    msg
                                }
                            }
                        )
                    } else {
                        conv
                    }
                }
            )
        }
    }

    private fun markAssistantMessageError(
        conversationId: String,
        messageId: String,
        errorText: String
    ) {
        _uiState.update { state ->
            state.copy(
                conversations = state.conversations.map { conv ->
                    if (conv.id == conversationId) {
                        conv.copy(
                            messages = conv.messages.map { msg ->
                                if (msg.id == messageId) {
                                    msg.copy(
                                        text = errorText,
                                        isStreaming = false,
                                        isError = true,
                                        statusNote = null
                                    )
                                } else {
                                    msg
                                }
                            },
                            updatedAtMillis = System.currentTimeMillis()
                        )
                    } else {
                        conv
                    }
                }
            )
        }
    }

    private fun finalizeActiveStreamingMessage(removeIfEmpty: Boolean) {
        _uiState.update { state ->
            state.copy(
                conversations = state.conversations.map { conv ->
                    conv.copy(
                        messages = conv.messages.mapNotNull { msg ->
                            if (!msg.isStreaming) {
                                msg
                            } else if (removeIfEmpty && msg.text.isBlank()) {
                                null
                            } else {
                                msg.copy(isStreaming = false)
                            }
                        }
                    )
                }
            )
        }
    }

    private fun updateActiveConversation(transform: (ChatConversation) -> ChatConversation) {
        _uiState.update { state ->
            state.copy(
                conversations = state.conversations.map { conv ->
                    if (conv.id == state.activeConversationId) transform(conv) else conv
                }
            )
        }
    }

    private fun buildConversationTitle(prompt: String): String {
        val cleaned = prompt.replace('\n', ' ').trim()
        return if (cleaned.length <= 36) cleaned else cleaned.take(33).trimEnd() + "…"
    }

    private fun decodeScaledBitmap(uri: Uri): Bitmap? {
        val resolver = getApplication<Application>().contentResolver
        val rawBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val maxSide = maxOf(info.size.width, info.size.height)
                if (maxSide > MAX_IMAGE_DIMENSION_PX) {
                    val scale = MAX_IMAGE_DIMENSION_PX.toFloat() / maxSide.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } ?: return null

        val maxDim = maxOf(rawBitmap.width, rawBitmap.height)
        if (maxDim <= MAX_IMAGE_DIMENSION_PX) return rawBitmap

        val ratio = MAX_IMAGE_DIMENSION_PX.toFloat() / maxDim.toFloat()
        val targetW = (rawBitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetH = (rawBitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(rawBitmap, targetW, targetH, true)
    }

    private fun hasInternetConnection(): Boolean {
        networkCheckOverride?.let { return it.invoke() }
        return runCatching {
            val cm = getApplication<Application>()
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(network) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }
}
