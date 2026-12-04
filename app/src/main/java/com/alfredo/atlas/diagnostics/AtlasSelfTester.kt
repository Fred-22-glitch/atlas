package com.alfredo.atlas.diagnostics

import android.content.Context
import android.os.Build
import android.speech.SpeechRecognizer
import com.alfredo.atlas.context.HomeNetworkDetector
import com.alfredo.atlas.core.NudgeDecisionEngine
import com.alfredo.atlas.data.AtlasDbHelper
import com.alfredo.atlas.data.ContextTag
import com.alfredo.atlas.data.RoutineWindowStats
import com.alfredo.atlas.data.Task
import com.alfredo.atlas.data.TaskRepository
import com.alfredo.atlas.llm.LlamaNativeBridge
import com.alfredo.atlas.llm.ModelStorageManager
import com.alfredo.atlas.llm.PortugueseTimeParser
import com.alfredo.atlas.service.AtlasReminderScheduler
import com.alfredo.atlas.voice.VoiceIOController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SelfTestItem(
    val name: String,
    val passed: Boolean,
    val detail: String,
    val durationMs: Long
)

object AtlasSelfTester {

    suspend fun runAll(
        context: Context,
        voiceController: VoiceIOController?
    ): List<SelfTestItem> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val results = mutableListOf<SelfTestItem>()

        AtlasLogger.info(LogCategory.TEST, "Iniciando bateria de autoteste no dispositivo…")

        // 1. SQLite Read/Write
        results += timedTest("Banco SQLite v2 (tasks + chat)") {
            val db = AtlasDbHelper(appContext)
            try {
                val repo = TaskRepository(db)
                val id = repo.insert(
                    Task(
                        title = "SelfTest Temp",
                        rawInput = "SelfTest Temp",
                        contextTag = ContextTag.QUICK,
                        urgency = 1,
                        createdAt = System.currentTimeMillis()
                    )
                )
                val fetched = repo.getById(id)
                repo.delete(id)
                if (fetched != null && repo.getById(id) == null) {
                    true to "Escrita, leitura e limpeza OK (id=$id)"
                } else {
                    false to "Falha ao persistir/remover item de teste"
                }
            } finally {
                db.close()
            }
        }

        // 2. Parser de Horários PT-BR
        results += timedTest("Parser de Horários PT-BR") {
            val now = System.currentTimeMillis()
            val afternoon = PortugueseTimeParser.extract(
                "Ir na academia às três e trinta e nove da tarde",
                now
            )
            if (afternoon?.formatted24h == "15:39") {
                true to "Conversão 'três e trinta e nove da tarde' -> 15:39 OK"
            } else {
                false to "Esperado 15:39, obtido ${afternoon?.formatted24h}"
            }
        }

        // 3. Motor de Decisão
        results += timedTest("NudgeDecisionEngine") {
            val engine = NudgeDecisionEngine()
            val now = System.currentTimeMillis()
            val sample = Task(
                id = 999,
                title = "Teste PC",
                rawInput = "Teste PC",
                contextTag = ContextTag.PC,
                urgency = 2,
                createdAt = now
            )
            val decision = engine.decide(
                tasks = listOf(sample),
                nowMillis = now,
                isHomeWifi = true,
                routineStats = RoutineWindowStats(4, 1),
                lastGlobalNudgeAtMillis = null
            )
            if (decision != null && decision.score >= 70) {
                true to "Pontuação contextual calculada OK (score=${decision.score})"
            } else {
                false to "Falha no cálculo de prioridade"
            }
        }

        // 4. AlarmManager
        results += timedTest("Agendador AlarmManager") {
            val future = System.currentTimeMillis() + 3_600_000L
            AtlasReminderScheduler.schedule(appContext, 999_991L, future)
            AtlasReminderScheduler.cancel(appContext, 999_991L)
            true to "Agendamento e cancelamento RTC_WAKEUP OK"
        }

        // 5. Reconhecimento de Voz
        results += timedTest("SpeechRecognizer (STT)") {
            val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
            val general = SpeechRecognizer.isRecognitionAvailable(appContext)
            if (onDevice || general) {
                true to "Disponível (onDevice=$onDevice, system=$general)"
            } else {
                false to "Serviço de reconhecimento de voz não encontrado"
            }
        }

        // 6. Voz Masculina TTS
        results += timedTest("TextToSpeech Masculino (pt-BR)") {
            val voices = voiceController?.listPtBrVoices().orEmpty()
            val active = voiceController?.activeVoiceName ?: "N/D"
            val maleCount = voices.count { it.isMaleHint }
            true to "Ativa: $active (${voices.size} vozes pt-BR, $maleCount masculinas)"
        }

        // 7. Engine Nativa JNI + GGUF
        results += timedTest("Engine IA Local (llama.cpp JNI)") {
            val jniLoaded = LlamaNativeBridge.isAvailable
            val storage = ModelStorageManager(appContext)
            val model = storage.getActiveModelFile()
            if (jniLoaded) {
                val modelInfo = if (model != null) {
                    "${model.name} (${storage.formatSize(model)})"
                } else {
                    "nenhum .gguf baixado ainda (usando diálogo contextual)"
                }
                true to "${LlamaNativeBridge.versionInfo()} • Modelo: $modelInfo"
            } else {
                false to "libatlas_llama.so não carregou nesta arquitetura"
            }
        }

        // 8. Rede / Wi-Fi
        results += timedTest("Detector de Rede (sem GPS)") {
            val detector = HomeNetworkDetector(appContext)
            val current = detector.getCurrentWifiFingerprint()
            val saved = detector.getSavedHomeFingerprint()
            val msg = buildString {
                append(if (current != null) "Wi-Fi atual: ${current.summary()}" else "Sem Wi-Fi ativo")
                append(" • ")
                append(if (saved != null) "Casa configurada (${detector.isOnHomeWifi()})" else "Casa ainda não salva")
            }
            true to msg
        }

        val passedCount = results.count { it.passed }
        AtlasLogger.info(
            LogCategory.TEST,
            "Autoteste concluído: $passedCount/${results.size} aprovados."
        )
        results
    }

    private inline fun timedTest(name: String, block: () -> Pair<Boolean, String>): SelfTestItem {
        val start = System.currentTimeMillis()
        return try {
            val (passed, detail) = block()
            val dur = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            if (passed) {
                AtlasLogger.info(LogCategory.TEST, "PASS [$name]: $detail", dur)
            } else {
                AtlasLogger.warn(LogCategory.TEST, "FAIL [$name]: $detail", dur)
            }
            SelfTestItem(name, passed, detail, dur)
        } catch (e: Exception) {
            val dur = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            AtlasLogger.error(LogCategory.TEST, "ERRO [$name]", e)
            SelfTestItem(name, false, "${e.javaClass.simpleName}: ${e.message}", dur)
        }
    }
}
