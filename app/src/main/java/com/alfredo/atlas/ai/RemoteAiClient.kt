package com.alfredo.atlas.ai

import android.content.Context
import com.alfredo.atlas.diagnostics.AtlasLogger
import com.alfredo.atlas.diagnostics.LogCategory
import java.net.HttpURLConnection
import java.net.URL

enum class AiBackendMode(val id: String, val label: String) {
    AUTO("auto", "Automático (Remoto/LAN -> Qwen Local -> Contextual)"),
    LOCAL_ONLY("local_only", "100% Offline no Aparelho (Qwen + Contextual)"),
    OLLAMA_LAN("ollama_lan", "Servidor Ollama na Rede Local + Fallback Offline"),
    GEMINI_CLOUD("gemini_cloud", "API Gemini + Fallback Offline");

    companion object {
        fun fromId(id: String?): AiBackendMode =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

class RemoteAiClient(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var mode: AiBackendMode
        get() = AiBackendMode.fromId(prefs.getString(KEY_MODE, AiBackendMode.AUTO.id))
        set(value) = prefs.edit().putString(KEY_MODE, value.id).apply()

    var ollamaBaseUrl: String
        get() = prefs.getString(KEY_OLLAMA_URL, DEFAULT_OLLAMA_URL).orEmpty()
        set(value) = prefs.edit().putString(KEY_OLLAMA_URL, value.trim().trimEnd('/')).apply()

    var ollamaModel: String
        get() = prefs.getString(KEY_OLLAMA_MODEL, DEFAULT_OLLAMA_MODEL).orEmpty()
        set(value) = prefs.edit().putString(KEY_OLLAMA_MODEL, value.trim()).apply()

    var geminiApiKey: String
        get() = prefs.getString(KEY_GEMINI_API_KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_GEMINI_API_KEY, value.trim()).apply()

    fun completeIfConfigured(systemPrompt: String, userPrompt: String): Pair<String, String>? {
        val currentMode = mode
        if (currentMode == AiBackendMode.LOCAL_ONLY) return null

        if ((currentMode == AiBackendMode.GEMINI_CLOUD || currentMode == AiBackendMode.AUTO) &&
            geminiApiKey.isNotBlank()
        ) {
            callGemini(systemPrompt, userPrompt)?.let { return it to "Gemini API" }
        }

        if ((currentMode == AiBackendMode.OLLAMA_LAN || currentMode == AiBackendMode.AUTO) &&
            ollamaBaseUrl.startsWith("http")
        ) {
            if (currentMode == AiBackendMode.OLLAMA_LAN) {
                callOllama(systemPrompt, userPrompt)?.let { return it to "Ollama ($ollamaModel)" }
            }
        }
        return null
    }

    private fun callOllama(systemPrompt: String, userPrompt: String): String? {
        val start = System.currentTimeMillis()
        return try {
            val endpoint = "${ollamaBaseUrl.trimEnd('/')}/api/generate"
            val payload = buildString {
                append("{")
                append("\"model\":\"").append(escapeJson(ollamaModel)).append("\",")
                append("\"system\":\"").append(escapeJson(systemPrompt)).append("\",")
                append("\"prompt\":\"").append(escapeJson(userPrompt)).append("\",")
                append("\"stream\":false,")
                append("\"options\":{\"temperature\":0.35}")
                append("}")
            }

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3_500
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }

            try {
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                val text = AtlasAssistantProtocol.extractJsonStringValue(raw, "response")
                if (!text.isNullOrBlank()) {
                    AtlasLogger.info(
                        LogCategory.AI,
                        "Resposta recebida via Ollama ($ollamaModel)",
                        System.currentTimeMillis() - start
                    )
                }
                text
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            AtlasLogger.warn(LogCategory.AI, "Ollama indisponível (${e.message}), seguindo para cérebro local.")
            null
        }
    }

    private fun callGemini(systemPrompt: String, userPrompt: String): String? {
        val key = geminiApiKey
        if (key.isBlank()) return null
        val start = System.currentTimeMillis()
        return try {
            val endpoint =
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$key"
            val payload = buildString {
                append("{")
                append("\"systemInstruction\":{\"parts\":[{\"text\":\"").append(escapeJson(systemPrompt)).append("\"}]},")
                append("\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":\"").append(escapeJson(userPrompt)).append("\"}]}],")
                append("\"generationConfig\":{\"temperature\":0.35,\"maxOutputTokens\":512}")
                append("}")
            }

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }

            try {
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                val text = AtlasAssistantProtocol.extractJsonStringValue(raw, "text")
                if (!text.isNullOrBlank()) {
                    AtlasLogger.info(
                        LogCategory.AI,
                        "Resposta recebida via Gemini API",
                        System.currentTimeMillis() - start
                    )
                }
                text
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            AtlasLogger.warn(LogCategory.AI, "Gemini API indisponível (${e.message}), usando cérebro offline.")
            null
        }
    }

    private fun escapeJson(value: String): String {
        val sb = StringBuilder(value.length + 16)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    companion object {
        private const val PREFS_NAME = "atlas_ai_config"
        private const val KEY_MODE = "ai_mode"
        private const val KEY_OLLAMA_URL = "ollama_url"
        private const val KEY_OLLAMA_MODEL = "ollama_model"
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"

        const val DEFAULT_OLLAMA_URL = "http://192.168.2.112:11434"
        const val DEFAULT_OLLAMA_MODEL = "qwen3:4b"
    }
}
