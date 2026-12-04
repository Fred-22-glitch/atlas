package com.alfredo.atlas.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.alfredo.atlas.diagnostics.AtlasLogger
import com.alfredo.atlas.diagnostics.LogCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private val mainHandler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: Pair<String, Boolean>? = null
    private var isListeningNow = false
    private var released = false
    private var listenStartedAt = 0L
    private var autoListenUtteranceId: String? = null

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    @Volatile
    var activeVoiceName: String = "pt-BR (inicializando…)"
        private set

    var autoFollowUpEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_FOLLOW_UP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_FOLLOW_UP, value).apply()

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
                attachUtteranceListener(tts)
                AtlasLogger.info(LogCategory.VOICE, "TTS pronto. Voz selecionada: $activeVoiceName")
            } else {
                AtlasLogger.warn(LogCategory.VOICE, "Idioma pt-BR ausente no motor TTS.")
            }

            pendingSpeech?.let { (queued, autoListen) ->
                pendingSpeech = null
                speak(queued, autoListenAfter = autoListen)
            }
        } else {
            ttsReady = false
            AtlasLogger.error(LogCategory.VOICE, "Falha ao inicializar TextToSpeech (status=$status).")
        }
    }

    private fun attachUtteranceListener(tts: TextToSpeech) {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _isSpeaking.value = true
            }

            override fun onDone(utteranceId: String?) {
                _isSpeaking.value = false
                if (!released && utteranceId != null && utteranceId == autoListenUtteranceId) {
                    autoListenUtteranceId = null
                    if (autoFollowUpEnabled) {
                        mainHandler.postDelayed({
                            if (!released && !isListeningNow) {
                                AtlasLogger.info(LogCategory.VOICE, "Reabrindo microfone automaticamente pós-pergunta.")
                                startListening()
                            }
                        }, 280L)
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                _isSpeaking.value = false
                autoListenUtteranceId = null
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                _isSpeaking.value = false
                autoListenUtteranceId = null
            }
        })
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
        tts.setSpeechRate(1.03f)
        activeVoiceName = target.name
        AtlasLogger.info(LogCategory.VOICE, "Voz alterada manualmente para: $activeVoiceName")
        if (speakSample) {
            speak("Olá, Alfredo. Aqui é o Atlas, pronto para organizar seu dia.", respectSilentMode = false)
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
            tts.setSpeechRate(1.03f)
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
            tts.setSpeechRate(1.03f)
            activeVoiceName = matchedAndroidVoice.name
        } else {
            tts.setPitch(0.84f)
            tts.setSpeechRate(1.03f)
            activeVoiceName = "pt-BR (timbre grave)"
        }
    }

    fun startListening(): Boolean {
        if (released) return false
        if (isListeningNow) {
            stopListening()
            return true
        }

        autoListenUtteranceId = null
        _isSpeaking.value = false
        textToSpeech?.stop()

        val recognizer = speechRecognizer ?: createBestRecognizer()
        if (recognizer == null) {
            val msg = "Reconhecimento de voz indisponível neste dispositivo."
            AtlasLogger.error(LogCategory.VOICE, msg)
            onStateChanged(VoiceCaptureState.Error(msg))
            return false
        }

        speechRecognizer = recognizer
        recognizer.setRecognitionListener(recognitionListener)

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
        }

        listenStartedAt = System.currentTimeMillis()
        isListeningNow = true
        _rmsLevel.value = 0.15f
        AtlasLogger.info(LogCategory.VOICE, "Microfone aberto para captura em pt-BR.")
        onStateChanged(VoiceCaptureState.Listening)
        recognizer.startListening(intent)
        return true
    }

    fun stopListening() {
        if (!isListeningNow) return
        speechRecognizer?.stopListening()
    }

    fun stopSpeakingAndListening() {
        autoListenUtteranceId = null
        _isSpeaking.value = false
        _rmsLevel.value = 0f
        textToSpeech?.stop()
        if (isListeningNow) {
            isListeningNow = false
            speechRecognizer?.cancel()
            onStateChanged(VoiceCaptureState.Idle)
        }
    }

    fun speak(
        text: String,
        respectSilentMode: Boolean = true,
        autoListenAfter: Boolean = false
    ) {
        if (released || text.isBlank()) return
        if (respectSilentMode && audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            AtlasLogger.info(LogCategory.VOICE, "Aparelho em modo silencioso/vibrar — resposta falada suprimida.")
            return
        }
        if (!ttsReady) {
            pendingSpeech = text to autoListenAfter
            return
        }
        val utteranceId = "atlas_tts_${System.currentTimeMillis()}"
        autoListenUtteranceId = if (autoListenAfter && autoFollowUpEnabled) utteranceId else null
        AtlasLogger.info(LogCategory.VOICE, "Falando (autoFollowUp=${autoListenUtteranceId != null}): \"$text\"")
        textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    fun release() {
        released = true
        isListeningNow = false
        autoListenUtteranceId = null
        _isSpeaking.value = false
        _rmsLevel.value = 0f
        pendingSpeech = null
        mainHandler.removeCallbacksAndMessages(null)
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

        override fun onRmsChanged(rmsdB: Float) {
            if (!isListeningNow) return
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1.0f)
            _rmsLevel.value = normalized
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            _rmsLevel.value = 0.1f
        }

        override fun onError(error: Int) {
            isListeningNow = false
            _rmsLevel.value = 0f
            speechRecognizer?.destroy()
            speechRecognizer = null
            val msg = VoiceResponseFormatter.mapSpeechError(error)
            AtlasLogger.warn(LogCategory.VOICE, "STT encerrado com código $error: $msg")
            if (!released) {
                onStateChanged(VoiceCaptureState.Error(msg))
            }
        }

        override fun onResults(results: Bundle?) {
            isListeningNow = false
            _rmsLevel.value = 0f
            if (released) return
            val elapsed = System.currentTimeMillis() - listenStartedAt
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val transcript = matches?.firstOrNull()?.trim().orEmpty()
            if (transcript.isNotEmpty()) {
                AtlasLogger.info(LogCategory.VOICE, "Transcrito: \"$transcript\"", elapsed)
                onStateChanged(VoiceCaptureState.Result(transcript))
            } else {
                val msg = VoiceResponseFormatter.mapSpeechError(SpeechRecognizer.ERROR_NO_MATCH)
                AtlasLogger.warn(LogCategory.VOICE, msg, elapsed)
                onStateChanged(VoiceCaptureState.Error(msg))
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
        private const val KEY_AUTO_FOLLOW_UP = "auto_follow_up_enabled"
    }
}
