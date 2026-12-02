package com.example.data

import android.graphics.Bitmap
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

interface ChatRepository {
    fun streamReply(
        history: List<ChatMessage>,
        userPrompt: String,
        attachmentBitmap: Bitmap?,
        modelOption: GeminiModelOption,
        persona: AssistantPersona
    ): Flow<String>

    suspend fun generateReply(
        history: List<ChatMessage>,
        userPrompt: String,
        attachmentBitmap: Bitmap?,
        modelOption: GeminiModelOption,
        persona: AssistantPersona
    ): String?
}

class GeminiChatRepository : ChatRepository {

    // Lazy default model ensures Firebase.ai is only evaluated upon first inference.
    private val defaultModel: GenerativeModel by lazy {
        createGenerativeModel(GeminiModelOption.BALANCED, AssistantPersona.GENERAL)
    }

    private val modelCache = ConcurrentHashMap<Pair<GeminiModelOption, AssistantPersona>, GenerativeModel>()

    private fun getModel(
        modelOption: GeminiModelOption,
        persona: AssistantPersona
    ): GenerativeModel {
        if (modelOption == GeminiModelOption.BALANCED && persona == AssistantPersona.GENERAL) {
            return defaultModel
        }
        return modelCache.getOrPut(modelOption to persona) {
            createGenerativeModel(modelOption, persona)
        }
    }

    private fun createGenerativeModel(
        modelOption: GeminiModelOption,
        persona: AssistantPersona
    ): GenerativeModel {
        return Firebase.ai.generativeModel(
            modelName = modelOption.modelId,
            systemInstruction = content { text(persona.systemInstruction) }
        )
    }

    override fun streamReply(
        history: List<ChatMessage>,
        userPrompt: String,
        attachmentBitmap: Bitmap?,
        modelOption: GeminiModelOption,
        persona: AssistantPersona
    ): Flow<String> {
        val model = getModel(modelOption, persona)
        val sdkHistory = buildSdkHistory(history)
        val promptContent = buildPromptContent(userPrompt, attachmentBitmap)

        val responseFlow = if (sdkHistory.isEmpty()) {
            model.generateContentStream(promptContent)
        } else {
            model.startChat(history = sdkHistory).sendMessageStream(promptContent)
        }

        return responseFlow
            .mapNotNull { chunk -> chunk.text }
            .flowOn(Dispatchers.IO)
    }

    override suspend fun generateReply(
        history: List<ChatMessage>,
        userPrompt: String,
        attachmentBitmap: Bitmap?,
        modelOption: GeminiModelOption,
        persona: AssistantPersona
    ): String? = withContext(Dispatchers.IO) {
        val model = getModel(modelOption, persona)
        val sdkHistory = buildSdkHistory(history)
        val promptContent = buildPromptContent(userPrompt, attachmentBitmap)
        val response = if (sdkHistory.isEmpty()) {
            model.generateContent(promptContent)
        } else {
            model.startChat(history = sdkHistory).sendMessage(promptContent)
        }
        response.text
    }

    private fun buildSdkHistory(history: List<ChatMessage>): List<Content> {
        return sanitizeHistoryForSdk(history).map { message ->
            val sdkRole = if (message.role == MessageRole.USER) "user" else "model"
            content(sdkRole) {
                message.attachmentBitmap?.let { image(it) }
                if (message.text.isNotBlank()) {
                    text(message.text)
                }
            }
        }
    }

    internal companion object {
        internal fun sanitizeHistoryForSdk(history: List<ChatMessage>): List<ChatMessage> {
            val validMessages = history.filter {
                !it.isError && !it.isStreaming && (it.text.isNotBlank() || it.attachmentBitmap != null)
            }
            val alternating = mutableListOf<ChatMessage>()
            for (msg in validMessages) {
                if (alternating.isEmpty()) {
                    if (msg.role == MessageRole.USER) {
                        alternating.add(msg)
                    }
                } else if (alternating.last().role != msg.role) {
                    alternating.add(msg)
                } else {
                    alternating[alternating.lastIndex] = msg
                }
            }
            if (alternating.lastOrNull()?.role == MessageRole.USER) {
                alternating.removeAt(alternating.lastIndex)
            }
            return alternating
        }
    }

    private fun buildPromptContent(userPrompt: String, attachmentBitmap: Bitmap?): Content {
        return content("user") {
            attachmentBitmap?.let { image(it) }
            if (userPrompt.isNotBlank()) {
                text(userPrompt)
            } else if (attachmentBitmap != null) {
                text("Please analyze this image.")
            }
        }
    }
}
