package com.alfredo.atlas.llm

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class LocalPhoneModelRunner(
    private val modelFileProvider: () -> File?,
    private val backend: LlamaEngineBackend = LlamaNativeBridge,
    private val idleUnloadDelayMs: Long = DEFAULT_IDLE_UNLOAD_MS,
    private val contextSize: Int = DEFAULT_CONTEXT_SIZE,
    private val threads: Int = defaultThreadCount(),
    private val inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default
) {

    private val mutex = Mutex()
    private val runnerScope = CoroutineScope(SupervisorJob() + inferenceDispatcher)

    @Volatile
    private var nativeHandle: Long = 0L

    @Volatile
    private var currentModelPath: String? = null

    private var idleUnloadJob: Job? = null

    val isNativeAvailable: Boolean
        get() = backend.isAvailable

    val isModelLoaded: Boolean
        get() = nativeHandle != 0L

    val loadedModelName: String?
        get() = currentModelPath?.substringAfterLast(File.separatorChar)

    fun engineInfo(): String = backend.versionInfo()

    fun hasInstalledModel(): Boolean = modelFileProvider()?.exists() == true

    suspend fun inferTriageJson(rawInput: String): String? = withContext(inferenceDispatcher) {
        runInference(
            systemPrompt = PromptContracts.TRIAGE_SYSTEM_PROMPT.trim(),
            userPrompt = PromptContracts.buildTriageUserPrompt(rawInput),
            grammar = PromptContracts.TRIAGE_GBNF_GRAMMAR.trim(),
            maxTokens = 128,
            temperature = 0.0f
        )
    }

    suspend fun inferShortNudge(
        title: String,
        contextTag: String,
        status: String
    ): String? = withContext(inferenceDispatcher) {
        runInference(
            systemPrompt = PromptContracts.NUDGE_SYSTEM_PROMPT.trim(),
            userPrompt = PromptContracts.buildNudgeUserPrompt(title, contextTag, status),
            grammar = null,
            maxTokens = 48,
            temperature = 0.35f
        )
    }

    suspend fun inferAssistantReply(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 320,
        temperature: Float = 0.35f
    ): String? = withContext(inferenceDispatcher) {
        runInference(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            grammar = null,
            maxTokens = maxTokens,
            temperature = temperature
        )
    }

    suspend fun unloadNow() {
        mutex.withLock {
            idleUnloadJob?.cancel()
            idleUnloadJob = null
            unloadInternal()
        }
    }

    fun close() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        val handle = nativeHandle
        nativeHandle = 0L
        currentModelPath = null
        if (handle != 0L) {
            backend.unloadModel(handle)
        }
        runnerScope.cancel()
    }

    private suspend fun runInference(
        systemPrompt: String,
        userPrompt: String,
        grammar: String?,
        maxTokens: Int,
        temperature: Float
    ): String? {
        if (!backend.isAvailable) return null
        val targetFile = modelFileProvider()?.takeIf { it.isFile && it.length() > 0L } ?: return null

        return mutex.withLock {
            idleUnloadJob?.cancel()
            idleUnloadJob = null

            val handle = ensureLoadedLocked(targetFile)
            if (handle == 0L) return@withLock null

            val output = runCatching {
                backend.complete(
                    handle = handle,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    grammar = grammar,
                    maxTokens = maxTokens,
                    temperature = temperature
                )
            }.getOrNull()

            scheduleIdleUnloadLocked()
            output
        }
    }

    private fun ensureLoadedLocked(modelFile: File): Long {
        val targetPath = modelFile.absolutePath
        if (nativeHandle != 0L && currentModelPath == targetPath) {
            return nativeHandle
        }

        if (nativeHandle != 0L) {
            unloadInternal()
        }

        val handle = backend.loadModel(
            modelPath = targetPath,
            contextSize = contextSize,
            threads = threads
        )
        if (handle != 0L) {
            nativeHandle = handle
            currentModelPath = targetPath
        }
        return handle
    }

    private fun scheduleIdleUnloadLocked() {
        idleUnloadJob?.cancel()
        if (idleUnloadDelayMs <= 0L) return
        idleUnloadJob = runnerScope.launch {
            delay(idleUnloadDelayMs)
            mutex.withLock {
                unloadInternal()
            }
        }
    }

    private fun unloadInternal() {
        val handle = nativeHandle
        nativeHandle = 0L
        currentModelPath = null
        if (handle != 0L) {
            backend.unloadModel(handle)
        }
    }

    companion object {
        const val DEFAULT_IDLE_UNLOAD_MS = 300_000L
        const val DEFAULT_CONTEXT_SIZE = 2048

        private fun defaultThreadCount(): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            return (cores / 2).coerceIn(2, 4)
        }
    }
}
