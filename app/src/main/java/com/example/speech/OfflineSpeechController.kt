package com.example.speech

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.example.data.VoskModelManager
import com.example.model.ActiveSpeechEngine
import com.example.model.SpeechEnginePreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import org.vosk.android.RecognitionListener as VoskRecognitionListener
import java.util.Locale

class OfflineSpeechController(
    private val context: Context,
    private val voskModelManager: VoskModelManager,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "OfflineSpeechController"
        private const val VOSK_SAMPLE_RATE = 16000.0f
        private const val VOSK_SILENCE_ENDPOINT_MS = 1400L
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private val _resolvedEngine = MutableStateFlow(ActiveSpeechEngine.UNAVAILABLE)
    val resolvedEngine: StateFlow<ActiveSpeechEngine> = _resolvedEngine.asStateFlow()

    private var androidRecognizer: SpeechRecognizer? = null
    private var voskModel: Model? = null
    private var voskService: SpeechService? = null
    private var voskEndpointJob: Job? = null
    private val voskSegments = mutableListOf<String>()
    private var currentVoskPartial = ""

    private var onFinalTranscript: ((String, ActiveSpeechEngine) -> Unit)? = null
    private var onErrorCallback: ((String) -> Unit)? = null

    fun isAndroidOnDeviceSupported(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        } else {
            false
        }
    }

    fun isAndroidRecognitionAvailable(): Boolean {
        return SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun isNetworkOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun resolveEngine(preference: SpeechEnginePreference): ActiveSpeechEngine {
        val voskReady = voskModelManager.checkModelExists()
        val onDeviceReady = isAndroidOnDeviceSupported()
        val legacyReady = isAndroidRecognitionAvailable()

        val engine = when (preference) {
            SpeechEnginePreference.VOSK_OFFLINE -> {
                if (voskReady) ActiveSpeechEngine.VOSK_OFFLINE
                else if (onDeviceReady) ActiveSpeechEngine.ANDROID_ON_DEVICE
                else if (legacyReady) ActiveSpeechEngine.ANDROID_LEGACY_OFFLINE
                else ActiveSpeechEngine.UNAVAILABLE
            }
            SpeechEnginePreference.ANDROID_ON_DEVICE -> {
                if (onDeviceReady) ActiveSpeechEngine.ANDROID_ON_DEVICE
                else if (legacyReady) ActiveSpeechEngine.ANDROID_LEGACY_OFFLINE
                else if (voskReady) ActiveSpeechEngine.VOSK_OFFLINE
                else ActiveSpeechEngine.UNAVAILABLE
            }
            SpeechEnginePreference.AUTO -> {
                if (voskReady) ActiveSpeechEngine.VOSK_OFFLINE
                else if (onDeviceReady) ActiveSpeechEngine.ANDROID_ON_DEVICE
                else if (legacyReady) ActiveSpeechEngine.ANDROID_LEGACY_OFFLINE
                else ActiveSpeechEngine.UNAVAILABLE
            }
        }
        _resolvedEngine.value = engine
        return engine
    }

    fun startListening(
        preference: SpeechEnginePreference,
        onResult: (transcript: String, engine: ActiveSpeechEngine) -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isListening.value) {
            stopListening()
            return
        }

        onFinalTranscript = onResult
        onErrorCallback = onError
        _partialTranscript.value = ""
        _rmsLevel.value = 0.1f

        val engine = resolveEngine(preference)
        when (engine) {
            ActiveSpeechEngine.VOSK_OFFLINE -> startVoskListening()
            ActiveSpeechEngine.ANDROID_ON_DEVICE,
            ActiveSpeechEngine.ANDROID_LEGACY_OFFLINE -> startAndroidSpeechRecognizer(engine)
            ActiveSpeechEngine.UNAVAILABLE -> {
                _isListening.value = false
                _rmsLevel.value = 0f
                onError(
                    "No offline speech engine available on this device yet. Open Engine Settings to download the 40 MB Universal Offline Pack or type your request below."
                )
            }
        }
    }

    fun stopListening() {
        voskEndpointJob?.cancel()
        if (voskService != null) {
            val captured = buildVoskTranscript()
            stopVoskInternal()
            _isListening.value = false
            _rmsLevel.value = 0f
            _partialTranscript.value = ""
            if (captured.isNotBlank()) {
                onFinalTranscript?.invoke(captured, ActiveSpeechEngine.VOSK_OFFLINE)
            }
            return
        }

        mainHandler.post {
            runCatching {
                androidRecognizer?.stopListening()
            }
        }
        _isListening.value = false
        _rmsLevel.value = 0f
    }

    private fun startVoskListening() {
        _isListening.value = true
        voskSegments.clear()
        currentVoskPartial = ""

        scope.launch {
            try {
                val model = withContext(Dispatchers.IO) {
                    voskModel ?: Model(voskModelManager.modelDirectory.absolutePath).also {
                        voskModel = it
                    }
                }
                val recognizer = Recognizer(model, VOSK_SAMPLE_RATE)
                val service = SpeechService(recognizer, VOSK_SAMPLE_RATE)
                voskService = service

                service.startListening(object : VoskRecognitionListener {
                    override fun onPartialResult(hypothesis: String?) {
                        val partial = parseVoskField(hypothesis, "partial")
                        if (partial.isNotBlank()) {
                            currentVoskPartial = partial
                            voskEndpointJob?.cancel()
                            val combined = (voskSegments + partial).joinToString(" ").trim()
                            _partialTranscript.value = combined
                            _rmsLevel.value = (0.35f + (partial.length % 6) * 0.1f).coerceIn(0.25f, 0.95f)
                        }
                    }

                    override fun onResult(hypothesis: String?) {
                        val text = parseVoskField(hypothesis, "text")
                        if (text.isNotBlank()) {
                            voskSegments.add(text)
                            currentVoskPartial = ""
                            val combined = voskSegments.joinToString(" ").trim()
                            _partialTranscript.value = combined
                            _rmsLevel.value = 0.25f
                            scheduleVoskAutoSubmit()
                        }
                    }

                    override fun onFinalResult(hypothesis: String?) {
                        val text = parseVoskField(hypothesis, "text")
                        if (text.isNotBlank()) {
                            voskSegments.add(text)
                        }
                        currentVoskPartial = ""
                        val finalOutput = voskSegments.joinToString(" ").trim()
                        stopVoskInternal()
                        _isListening.value = false
                        _rmsLevel.value = 0f
                        _partialTranscript.value = ""
                        if (finalOutput.isNotBlank()) {
                            mainHandler.post {
                                onFinalTranscript?.invoke(finalOutput, ActiveSpeechEngine.VOSK_OFFLINE)
                            }
                        }
                    }

                    override fun onError(exception: Exception?) {
                        Log.e(TAG, "Vosk recognition error", exception)
                        stopVoskInternal()
                        _isListening.value = false
                        _rmsLevel.value = 0f
                        _partialTranscript.value = ""
                        mainHandler.post {
                            onErrorCallback?.invoke(
                                exception?.localizedMessage ?: "Offline voice recognition failed."
                            )
                        }
                    }

                    override fun onTimeout() {
                        val finalOutput = buildVoskTranscript()
                        stopVoskInternal()
                        _isListening.value = false
                        _rmsLevel.value = 0f
                        _partialTranscript.value = ""
                        if (finalOutput.isNotBlank()) {
                            mainHandler.post {
                                onFinalTranscript?.invoke(finalOutput, ActiveSpeechEngine.VOSK_OFFLINE)
                            }
                        }
                    }
                })
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize Vosk SpeechService", e)
                stopVoskInternal()
                _isListening.value = false
                _rmsLevel.value = 0f
                mainHandler.post {
                    onErrorCallback?.invoke(
                        "Could not start Vosk offline engine: ${e.localizedMessage ?: "Microphone unavailable"}"
                    )
                }
            }
        }
    }

    private fun scheduleVoskAutoSubmit() {
        voskEndpointJob?.cancel()
        voskEndpointJob = scope.launch {
            delay(VOSK_SILENCE_ENDPOINT_MS)
            val finalOutput = buildVoskTranscript()
            if (finalOutput.isNotBlank() && _isListening.value) {
                stopVoskInternal()
                _isListening.value = false
                _rmsLevel.value = 0f
                _partialTranscript.value = ""
                onFinalTranscript?.invoke(finalOutput, ActiveSpeechEngine.VOSK_OFFLINE)
            }
        }
    }

    private fun buildVoskTranscript(): String {
        val all = buildList {
            addAll(voskSegments)
            if (currentVoskPartial.isNotBlank()) add(currentVoskPartial)
        }
        return all.joinToString(" ").trim()
    }

    private fun parseVoskField(jsonString: String?, field: String): String {
        if (jsonString.isNullOrBlank()) return ""
        return runCatching {
            JSONObject(jsonString).optString(field, "").trim()
        }.getOrDefault("")
    }

    private fun stopVoskInternal() {
        voskEndpointJob?.cancel()
        voskEndpointJob = null
        runCatching {
            voskService?.stop()
            voskService?.shutdown()
        }
        voskService = null
    }

    private fun startAndroidSpeechRecognizer(engine: ActiveSpeechEngine) {
        mainHandler.post {
            try {
                androidRecognizer?.destroy()
                val recognizer = if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    engine == ActiveSpeechEngine.ANDROID_ON_DEVICE
                ) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(context)
                }
                androidRecognizer = recognizer

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        _isListening.value = true
                    }

                    override fun onBeginningOfSpeech() {
                        _rmsLevel.value = 0.35f
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1.0f)
                        _rmsLevel.value = normalized
                    }

                    override fun onBufferReceived(buffer: ByteArray?) = Unit

                    override fun onEndOfSpeech() {
                        _rmsLevel.value = 0.1f
                    }

                    override fun onError(error: Int) {
                        _isListening.value = false
                        _rmsLevel.value = 0f
                        val partialFallback = _partialTranscript.value.trim()
                        _partialTranscript.value = ""

                        if (partialFallback.isNotBlank() &&
                            (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                                error == SpeechRecognizer.ERROR_NO_MATCH)
                        ) {
                            onFinalTranscript?.invoke(partialFallback, engine)
                            return
                        }

                        val message = when (error) {
                            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error. Check microphone availability."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                            SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Tap the orb and speak clearly."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected. Tap the orb to try again."
                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                "System recognizer requested network. Download the Universal Offline Pack in Engine Settings for 100% offline speech."
                            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                                "On-device language pack isn't installed. Download the Universal Offline Pack in Engine Settings."
                            else -> "Speech recognition error ($error). Try again or install the Universal Offline Pack."
                        }
                        onErrorCallback?.invoke(message)
                    }

                    override fun onResults(results: Bundle?) {
                        _isListening.value = false
                        _rmsLevel.value = 0f
                        _partialTranscript.value = ""
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val best = matches?.firstOrNull()?.trim().orEmpty()
                        if (best.isNotBlank()) {
                            onFinalTranscript?.invoke(best, engine)
                        } else {
                            onErrorCallback?.invoke("No speech recognized. Please try again.")
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partials =
                            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val latest = partials?.firstOrNull()?.trim().orEmpty()
                        if (latest.isNotBlank()) {
                            _partialTranscript.value = latest
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                }

                _isListening.value = true
                recognizer.startListening(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Android SpeechRecognizer failed to start", e)
                _isListening.value = false
                _rmsLevel.value = 0f
                onErrorCallback?.invoke(
                    "Unable to start system speech recognizer. Try downloading the Universal Offline Pack in Engine Settings."
                )
            }
        }
    }

    fun release() {
        stopVoskInternal()
        runCatching { voskModel?.close() }
        voskModel = null
        mainHandler.post {
            runCatching {
                androidRecognizer?.destroy()
                androidRecognizer = null
            }
        }
    }
}
