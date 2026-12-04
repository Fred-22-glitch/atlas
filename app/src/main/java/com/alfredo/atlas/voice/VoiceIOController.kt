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

data class InstalledVoiceOption(
    val name: String,
    val displayLabel: String,
    val isMaleHint: Boolean,
    val isOffline: Boolean
)

sealed class VoiceCaptureState {
    data object Idle : VoiceCaptureState()
    data object Listening : VoiceCaptureState()
    data class Partial(val text: String) : VoiceCaptureState()
    data class Result(val text: String) : VoiceCaptureState()
    data class Error(val message: String) : VoiceCaptureState()
}

class VoiceIOController(
    context: Context,
    private val onStateChanged: (VoiceCaptureState) -> Unit = {}
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeechText: String? = null
    private var isListeningNow = false
    private var released = false

    @Volatile
    var activeVoiceName: String = "pt-BR (inicializando…)"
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
                applyPreferredOrMaleVoice(tts)
            }

            pendingSpeechText?.let { queued ->
                pendingSpeechText = null
                speak(queued)
            }
        } else {
            ttsReady = false
        }
    }

    fun listPtBrVoices(): List<InstalledVoiceOption> {
        val tts = textToSpeech ?: return emptyList()
        if (!ttsReady) return emptyList()
        val voices = runCatching { tts.voices.orEmpty().toList() }.getOrDefault(emptyList())
        return voices
            .filter { it.locale?.language.equals("pt", ignoreCase = true) }
            .map { voice ->
                val candidate = VoiceCandidate(
                    name = voice.name.orEmpty(),
                    language = voice.locale?.language.orEmpty(),
                    country = voice.locale?.country.orEmpty(),
                    requiresNetwork = voice.isNetworkConnectionRequired,
                    quality = voice.quality,
                    features = voice.features.orEmpty()
                )
                val male = MaleVoiceSelector.isExplicitlyMale(candidate)
                val offline = !voice.isNetworkConnectionRequired
                val tag = buildList {
                    if (male) add("Masculina")
                    add(if (offline) "Offline" else "Rede")
                }.joinToString(" • ")
                InstalledVoiceOption(
                    name = voice.name,
                    displayLabel = "$tag — ${voice.name}",
                    isMaleHint = male,
                    isOffline = offline
                )
            }
            .sortedWith(
                compareByDescending<InstalledVoiceOption> { it.isMaleHint }
                    .thenByDescending { it.isOffline }
                    .thenBy { it.name }
            )
    }

    fun selectVoiceByName(voiceName: String, speakSample: Boolean = true): Boolean {
        val tts = textToSpeech ?: return false
        if (!ttsReady) return false
        val target = runCatching { tts.voices.orEmpty().firstOrNull { it.name == voiceName } }.getOrNull()
            ?: return false

        prefs.edit().putString(KEY_PREFERRED_VOICE, target.name).apply()
        tts.voice = target
        val candidate = VoiceCandidate(
            name = target.name.orEmpty(),
            language = target.locale?.language.orEmpty(),
            country = target.locale?.country.orEmpty(),
            requiresNetwork = target.isNetworkConnectionRequired,
            quality = target.quality,
            features = target.features.orEmpty()
        )
        tts.setPitch(if (MaleVoiceSelector.isExplicitlyMale(candidate)) 0.96f else 0.86f)
        tts.setSpeechRate(1.02f)
        activeVoiceName = target.name
        if (speakSample) {
            speak("Olá, sou o Atlas. Estou pronto para ajudar.", respectSilentMode = false)
        }
        return true
    }

    private fun applyPreferredOrMaleVoice(tts: TextToSpeech) {
        val availableVoices = runCatching { tts.voices.orEmpty().toList() }.getOrDefault(emptyList())
        val savedName = prefs.getString(KEY_PREFERRED_VOICE, null)
        val savedVoice = savedName?.let { name -> availableVoices.firstOrNull { it.name == name } }

        if (savedVoice != null) {
            val candidate = VoiceCandidate(
                name = savedVoice.name.orEmpty(),
                language = savedVoice.locale?.language.orEmpty(),
                country = savedVoice.locale?.country.orEmpty(),
                requiresNetwork = savedVoice.isNetworkConnectionRequired,
                quality = savedVoice.quality,
                features = savedVoice.features.orEmpty()
            )
            tts.voice = savedVoice
            tts.setPitch(if (MaleVoiceSelector.isExplicitlyMale(candidate)) 0.96f else 0.86f)
            tts.setSpeechRate(1.02f)
            activeVoiceName = savedVoice.name
            return
        }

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
            tts.setPitch(0.96f)
            tts.setSpeechRate(1.02f)
            activeVoiceName = matchedAndroidVoice.name
        } else {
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

        // Interrompe fala anterior e abre o microfone imediatamente (zero bloqueio).
        textToSpeech?.stop()

        val recognizer = speechRecognizer ?: createBestRecognizer()
        if (recognizer == null) {
            onStateChanged(
                VoiceCaptureState.Error(
                    "Reconhecimento de voz indisponível neste dispositivo."
                )
            )
            return false
        }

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
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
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
            // Recria o recognizer na próxima tentativa caso tenha entrado em estado de erro.
            speechRecognizer?.destroy()
            speechRecognizer = null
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

    companion object {
        private const val PREFS_NAME = "atlas_voice_prefs"
        private const val KEY_PREFERRED_VOICE = "preferred_voice_name"
    }
}
