package com.example.data

import android.graphics.Bitmap
import java.util.UUID

enum class GeminiModelOption(
    val modelId: String,
    val displayName: String,
    val badge: String,
    val description: String
) {
    BALANCED(
        modelId = "gemini-3.8-flash",
        displayName = "Gemini 3.8 Flash",
        badge = "Balanced",
        description = "Frontier-class reasoning & coding with streaming speed"
    ),
    FAST(
        modelId = "gemini-3.5-flash-lite",
        displayName = "Gemini 3.5 Flash-Lite",
        badge = "Ultra Fast",
        description = "Lightweight low-latency replies for quick questions"
    )
}

enum class AssistantPersona(
    val label: String,
    val systemInstruction: String
) {
    GENERAL(
        label = "General",
        systemInstruction = "You are Lumina, a helpful, accurate, and thoughtful AI assistant. " +
            "You fluently understand and respond in English, Hindi (हिन्दी), and Hinglish—always reply in the same language the user writes in unless asked otherwise. " +
            "Help clearly with education, science, mathematics, general knowledge, technology, and everyday questions, using concise headings, step-by-step explanations, bullet points, and fenced code blocks when helpful."
    ),
    CODER(
        label = "Code",
        systemInstruction = "You are Lumina, a senior software engineer and STEM tutor. " +
            "You support both English and Hindi (हिन्दी) explanations. " +
            "Provide accurate, idiomatic, production-ready code inside fenced code blocks, explain math/algorithms clearly step by step, and keep answers concise."
    ),
    WRITER(
        label = "Writer",
        systemInstruction = "You are Lumina, a sharp editor and multilingual writer fluent in English and Hindi (हिन्दी). " +
            "Produce clear, engaging, well-structured writing, essays, summaries, and everyday communication tailored to the user's language, tone, and audience."
    )
}

enum class MessageRole {
    USER,
    ASSISTANT
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val attachmentBitmap: Bitmap? = null,
    val isStreaming: Boolean = false,
    val isError: Boolean = false,
    val statusNote: String? = null,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class ChatConversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New chat",
    val messages: List<ChatMessage> = emptyList(),
    val modelOption: GeminiModelOption = GeminiModelOption.BALANCED,
    val persona: AssistantPersona = AssistantPersona.GENERAL,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

sealed interface ChatGenerationState {
    data object Idle : ChatGenerationState
    data object Loading : ChatGenerationState
    data class Streaming(val messageId: String) : ChatGenerationState
    data class Error(val message: String) : ChatGenerationState
}

data class StarterPrompt(
    val title: String,
    val subtitle: String,
    val prompt: String
)
