package com.alfredo.atlas.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

sealed class VoiceCaptureState {
    data object Idle : VoiceCaptureState()
    data object Listening : VoiceCaptureState()
    data class Partial(val text: String) : VoiceCaptureState()
    data class Result(val text: String) : VoiceCaptureState()
    data class Error(val message: String) : VoiceCaptureState()
}

class VoiceIOController(
    context: Context,
    private val onStateChanged: (VoiceCaptureState) -> Unit
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeechText: String? = null
    private var isListeningNow = false
    private var released = false

    @Volatile
    var activeVoiceName: String = "pt-BR padrão"
        private set

    val isListening: Boolean
        get() = isListeningNow

    init {
        textToSpeech = TextToSpeech(appContext, this)
    }

    override fun onInit(status: Int) {
        if (released) return
        val tts = textToSpeech ?: return
        if (status == TextToSpeech.SUCCESS) {
            val ptBr = Locale.forLanguageTag("pt-BR")
            val langResult = tts.setLanguage(ptBr)
            ttsReady = langResult != TextToSpeech.LANG_MISSING_DATA &&
                langResult != TextToSpeech.LANG_NOT_SUPPORTED

            if (ttsReady) {
                configureMaleVoice(tts)
            }

            pendingSpeechText?.let { queued ->
                pendingSpeechText = null
                speak(queued)
            }
        } else {
            ttsReady = false
        }
    }

    private fun configureMaleVoice(tts: TextToSpeech) {
        val availableVoices = runCatching { tts.voices.orEmpty().toList() }.getOrDefault(emptyList())
        val candidates = availableVoices.map { voice ->
            VoiceCandidate(
                name = voice.name.orEmpty(),
                language = voice.locale?.language.orEmpty(),
                country = voice.locale?.country.orEmpty(),
                requiresNetwork = voice.isNetworkConnectionRequired,
                quality = voice.quality,
                features = voice.features.orEmpty()
            )
        }

        val bestMale = MaleVoiceSelector.selectBestMalePtBrVoice(candidates)
        val matchedAndroidVoice = bestMale?.let { chosen ->
            availableVoices.firstOrNull { it.name == chosen.name }
        }

        if (matchedAndroidVoice != null) {
            tts.voice = matchedAndroidVoice
            tts.setPitch(0.95f)
            tts.setSpeechRate(1.02f)
            activeVoiceName = matchedAndroidVoice.name
        } else {
            // Caso o aparelho ainda não tenha um pacote masculino instalado, reduz o timbre para voz masculina discreta.
            tts.setPitch(0.84f)
            tts.setSpeechRate(1.02f)
            activeVoiceName = "pt-BR (timbre grave)"
        }
    }

    fun startListening(): Boolean {
        if (released) return false
        if (isListeningNow) {
            stopListening()
            return true
        }

        textToSpeech?.stop()

        val recognizer = createBestRecognizer()
        if (recognizer == null) {
            onStateChanged(
                VoiceCaptureState.Error(
                    "Reconhecimento de voz indisponível neste dispositivo."
                )
            )
            return false
        }

        speechRecognizer?.destroy()
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(recognitionListener)

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        isListeningNow = true
        onStateChanged(VoiceCaptureState.Listening)
        recognizer.startListening(intent)
        return true
    }

    fun stopListening() {
        if (!isListeningNow) return
        speechRecognizer?.stopListening()
    }

    fun cancelListening() {
        isListeningNow = false
        speechRecognizer?.cancel()
        onStateChanged(VoiceCaptureState.Idle)
    }

    fun speak(text: String, respectSilentMode: Boolean = true) {
        if (released || text.isBlank()) return
        if (respectSilentMode && audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            return
        }
        if (!ttsReady) {
            pendingSpeechText = text
            return
        }
        textToSpeech?.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "atlas_tts_${System.currentTimeMillis()}"
        )
    }

    fun release() {
        released = true
        isListeningNow = false
        pendingSpeechText = null
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        ttsReady = false
    }

    private fun createBestRecognizer(): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        ) {
            return SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        }
        if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
            return SpeechRecognizer.createSpeechRecognizer(appContext)
        }
        return null
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (!released) onStateChanged(VoiceCaptureState.Listening)
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
            isListeningNow = false
            if (!released) {
                onStateChanged(VoiceCaptureState.Error(VoiceResponseFormatter.mapSpeechError(error)))
            }
        }

        override fun onResults(results: Bundle?) {
            isListeningNow = false
            if (released) return
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val transcript = matches?.firstOrNull()?.trim().orEmpty()
            if (transcript.isNotEmpty()) {
                onStateChanged(VoiceCaptureState.Result(transcript))
            } else {
                onStateChanged(
                    VoiceCaptureState.Error(
                        VoiceResponseFormatter.mapSpeechError(SpeechRecognizer.ERROR_NO_MATCH)
                    )
                )
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (released || !isListeningNow) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                onStateChanged(VoiceCaptureState.Partial(partial))
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
