package com.alfredo.atlas.llm

import com.alfredo.atlas.data.ContextTag
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalPhoneModelRunnerTest {

    private class FakeLlamaBackend(
        override val isAvailable: Boolean = true,
        private val triageResponse: String? =
            """{"title":"Limpar o PC do servidor","context_tag":"pc","urgency":2,"status":"open","delay_minutes":0}""",
        private val nudgeResponse: String? = "No PC de casa agora, aproveite para limpar o servidor."
    ) : LlamaEngineBackend {
        var loadCalls = 0
        var unloadCalls = 0
        var lastGrammar: String? = null
        private var nextHandle = 100L

        override fun versionInfo(): String = "fake-llama"

        override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long {
            loadCalls++
            return nextHandle++
        }

        override fun complete(
            handle: Long,
            systemPrompt: String,
            userPrompt: String,
            grammar: String?,
            maxTokens: Int,
            temperature: Float
        ): String? {
            lastGrammar = grammar
            return if (grammar != null) triageResponse else nudgeResponse
        }

        override fun unloadModel(handle: Long) {
            unloadCalls++
        }
    }

    @Test
    fun lazyLoadsOnFirstInferenceAndUnloadsAfterIdleTimeout() = runBlocking {
        val tempModel = File.createTempFile("qwen-test-", ".gguf").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
            deleteOnExit()
        }
        val backend = FakeLlamaBackend()
        val runner = LocalPhoneModelRunner(
            modelFileProvider = { tempModel },
            backend = backend,
            idleUnloadDelayMs = 150L
        )

        try {
            // Nunca carrega antes da primeira inferência.
            assertFalse(runner.isModelLoaded)
            assertEquals(0, backend.loadCalls)

            val output = runner.inferTriageJson("lembra de limpar o pc do servidor")
            assertNotNull(output)
            assertTrue(runner.isModelLoaded)
            assertEquals(1, backend.loadCalls)
            assertTrue(backend.lastGrammar.orEmpty().contains("context_tag"))

            // Segunda chamada reutiliza modelo carregado.
            runner.inferShortNudge("Limpar o PC do servidor", "pc", "open")
            assertEquals(1, backend.loadCalls)

            // Após ociosidade, descarrega automaticamente da RAM.
            delay(300L)
            assertFalse(runner.isModelLoaded)
            assertEquals(1, backend.unloadCalls)
        } finally {
            runner.close()
            tempModel.delete()
        }
    }

    @Test
    fun hybridParserUsesLocalQwenWhenAvailableAndFallsBackCleanlyOtherwise() = runBlocking {
        val tempModel = File.createTempFile("qwen-hybrid-", ".gguf").apply {
            writeBytes(byteArrayOf(9, 8, 7))
            deleteOnExit()
        }
        val healthyBackend = FakeLlamaBackend()
        val healthyRunner = LocalPhoneModelRunner(
            modelFileProvider = { tempModel },
            backend = healthyBackend,
            idleUnloadDelayMs = 5_000L
        )

        try {
            val hybridWithLlm = HybridTaskInputParser(localRunner = healthyRunner)
            val llmResult = hybridWithLlm.parseDetailed("lembra de limpar o PC do servidor")
            assertEquals(ParseOrigin.LOCAL_QWEN, llmResult.origin)
            assertEquals(ContextTag.PC, llmResult.draft.contextTag)
            assertEquals("No PC de casa agora, aproveite para limpar o servidor.", llmResult.draft.nudgeText)

            // Sem modelo instalado -> fallback determinístico instantâneo.
            val emptyRunner = LocalPhoneModelRunner(
                modelFileProvider = { null },
                backend = healthyBackend
            )
            val fallbackResult = HybridTaskInputParser(localRunner = emptyRunner)
                .parseDetailed("Lembra de guardar a chave na mochila")
            assertEquals(ParseOrigin.DETERMINISTIC_FALLBACK, fallbackResult.origin)
            assertEquals(ContextTag.HOME, fallbackResult.draft.contextTag)
            emptyRunner.close()

            // JSON inválido retornado pelo modelo -> fallback determinístico sem erro.
            val brokenRunner = LocalPhoneModelRunner(
                modelFileProvider = { tempModel },
                backend = FakeLlamaBackend(triageResponse = "invalido")
            )
            val recoveredResult = HybridTaskInputParser(localRunner = brokenRunner)
                .parseDetailed("Tenho que mandar mensagem para a orientadora")
            assertEquals(ParseOrigin.DETERMINISTIC_FALLBACK, recoveredResult.origin)
            assertEquals(ContextTag.QUICK, recoveredResult.draft.contextTag)
            brokenRunner.close()
        } finally {
            healthyRunner.close()
            tempModel.delete()
        }
    }
}
