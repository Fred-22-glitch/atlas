package com.alfredo.atlas.llm

interface LlamaEngineBackend {
    val isAvailable: Boolean
    fun versionInfo(): String
    fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long
    fun complete(
        handle: Long,
        systemPrompt: String,
        userPrompt: String,
        grammar: String?,
        maxTokens: Int,
        temperature: Float
    ): String?
    fun unloadModel(handle: Long)
}

object LlamaNativeBridge : LlamaEngineBackend {

    private val loaded: Boolean = runCatching {
        System.loadLibrary("atlas_llama")
        true
    }.getOrDefault(false)

    override val isAvailable: Boolean
        get() = loaded

    override fun versionInfo(): String {
        return if (loaded) {
            runCatching { nativeVersionInfo() }.getOrDefault("llama.cpp indisponível")
        } else {
            "Biblioteca nativa não carregada (modo fallback determinístico)"
        }
    }

    override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long {
        if (!loaded) return 0L
        return nativeLoadModel(modelPath, contextSize, threads)
    }

    override fun complete(
        handle: Long,
        systemPrompt: String,
        userPrompt: String,
        grammar: String?,
        maxTokens: Int,
        temperature: Float
    ): String? {
        if (!loaded || handle == 0L) return null
        return nativeComplete(handle, systemPrompt, userPrompt, grammar, maxTokens, temperature)
    }

    override fun unloadModel(handle: Long) {
        if (!loaded || handle == 0L) return
        nativeUnloadModel(handle)
    }

    private external fun nativeVersionInfo(): String

    private external fun nativeLoadModel(
        modelPath: String,
        contextSize: Int,
        threads: Int
    ): Long

    private external fun nativeComplete(
        handle: Long,
        systemPrompt: String,
        userPrompt: String,
        grammar: String?,
        maxTokens: Int,
        temperature: Float
    ): String?

    private external fun nativeUnloadModel(handle: Long)
}
