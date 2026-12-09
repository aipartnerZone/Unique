package com.example.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

data class TtsState(
    val isReady: Boolean = false,
    val isGeneratingVoice: Boolean = false,
    val isSpeaking: Boolean = false,
    val usingNeuralVoice: Boolean = true,
    val activeLocaleLabel: String = "Munna Neural Voice (Hindi)",
    val errorMessage: String? = null
)

/**
 * Dual-tier Human-Like Voice Engine for Munna AI:
 * 1. Primary: Gemini 3.1 Flash Neural TTS (`gemini-3.1-flash-tts-preview`) via Firebase AI Logic,
 *    generating warm, expressive, real-human Hindi/Hinglish speech played via AudioTrack / MediaPlayer.
 * 2. Instant Fallback: Selects Android's highest-quality Indian Neural/Network voice (hi-IN / en-IN)
 *    whenever offline or if neural synthesis exceeds the low-latency timeout budget.
 */
class MunnaTtsManager(context: Context) {

    private val appContext = context.applicationContext
    private val ttsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var androidTts: TextToSpeech? = null
    private var activeSpeechJob: Job? = null

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    @Volatile
    private var activeMediaPlayer: MediaPlayer? = null

    private val _ttsState = MutableStateFlow(TtsState())
    val ttsState: StateFlow<TtsState> = _ttsState.asStateFlow()

    // Lazy initialization so Firebase.ai is only accessed after App Check is configured
    private val geminiTtsModel by lazy {
        Firebase.ai.generativeModel(
            modelName = NEURAL_TTS_MODEL,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.AUDIO)
            }
        )
    }

    init {
        initAndroidFallbackTts()
    }

    private fun initAndroidFallbackTts() {
        try {
            androidTts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = androidTts ?: return@TextToSpeech
                    val selectedLabel = selectBestIndianVoice(engine)

                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            _ttsState.value = _ttsState.value.copy(
                                isGeneratingVoice = false,
                                isSpeaking = true
                            )
                        }

                        override fun onDone(utteranceId: String?) {
                            _ttsState.value = _ttsState.value.copy(
                                isGeneratingVoice = false,
                                isSpeaking = false
                            )
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            _ttsState.value = _ttsState.value.copy(
                                isGeneratingVoice = false,
                                isSpeaking = false
                            )
                        }
                    })

                    _ttsState.value = _ttsState.value.copy(
                        isReady = true,
                        activeLocaleLabel = selectedLabel,
                        errorMessage = null
                    )
                } else {
                    Log.w(TAG, "Android fallback TTS initialization returned status: $status")
                    // Still mark ready because Gemini Neural TTS can speak over AudioTrack
                    _ttsState.value = _ttsState.value.copy(
                        isReady = true,
                        activeLocaleLabel = "Munna Neural Voice",
                        errorMessage = null
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize fallback TextToSpeech", e)
            _ttsState.value = _ttsState.value.copy(
                isReady = true,
                activeLocaleLabel = "Munna Neural Voice",
                errorMessage = null
            )
        }
    }

    /**
     * Picks the most natural, highest-quality Indian Hindi/Hinglish voice installed on the device
     * instead of the robotic default voice.
     */
    private fun selectBestIndianVoice(engine: TextToSpeech): String {
        val hindiLocale = Locale.forLanguageTag("hi-IN")
        val indiaEngLocale = Locale.forLanguageTag("en-IN")

        val availableVoices: Set<Voice> = try {
            engine.voices.orEmpty()
        } catch (_: Exception) {
            emptySet()
        }

        val bestHindiVoice = availableVoices
            .filter { voice ->
                val tag = voice.locale?.toLanguageTag()?.lowercase().orEmpty()
                tag.startsWith("hi") && !voice.isNetworkConnectionRequired
            }
            .sortedWith(
                compareByDescending<Voice> { it.quality }
                    .thenByDescending { it.name.lowercase().contains("hid") || it.name.lowercase().contains("hie") || it.name.lowercase().contains("male") }
                    .thenBy { it.latency }
            )
            .firstOrNull()
            ?: availableVoices
                .filter { it.locale?.toLanguageTag()?.lowercase().orEmpty().startsWith("hi") }
                .maxByOrNull { it.quality }

        if (bestHindiVoice != null) {
            engine.voice = bestHindiVoice
            return "हिंदी नेचुरल वॉइस (hi-IN)"
        }

        val hindiResult = engine.setLanguage(hindiLocale)
        if (hindiResult != TextToSpeech.LANG_MISSING_DATA &&
            hindiResult != TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            return "हिंदी (hi-IN)"
        }

        val bestIndianEnglish = availableVoices
            .filter { it.locale?.toLanguageTag()?.lowercase().orEmpty() == "en-in" }
            .maxByOrNull { it.quality }
        if (bestIndianEnglish != null) {
            engine.voice = bestIndianEnglish
            return "हिंग्लिश नेचुरल (en-IN)"
        }

        val enResult = engine.setLanguage(indiaEngLocale)
        return if (enResult != TextToSpeech.LANG_MISSING_DATA &&
            enResult != TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            "हिंग्लिश (en-IN)"
        } else {
            engine.language = Locale.US
            "English (Default)"
        }
    }

    /**
     * Speaks the given text in Munna's natural human-like neural voice (Gemini 3.1 Flash TTS),
     * automatically falling back to the highest-quality local Indian voice if offline or timed out.
     */
    fun speak(
        text: String,
        enabled: Boolean = true,
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        preferNeuralVoice: Boolean = true
    ) {
        if (!enabled) return
        val cleanedText = sanitizeForNaturalSpeech(text)
        if (cleanedText.isBlank()) return

        stop()

        if (!preferNeuralVoice) {
            speakWithAndroidFallback(cleanedText, speechRate, pitch)
            return
        }

        activeSpeechJob = ttsScope.launch {
            _ttsState.value = _ttsState.value.copy(
                isGeneratingVoice = true,
                isSpeaking = false,
                errorMessage = null
            )

            val neuralResult = try {
                synthesizeWithGeminiNeuralTts(cleanedText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini neural TTS unavailable, switching to natural local voice: ${e.message}")
                null
            }

            currentCoroutineContext().ensureActive()

            if (neuralResult != null && neuralResult.audioBytes.isNotEmpty()) {
                _ttsState.value = _ttsState.value.copy(
                    isGeneratingVoice = false,
                    isSpeaking = true,
                    usingNeuralVoice = true,
                    activeLocaleLabel = "Munna Real Voice (Neural)"
                )
                try {
                    playSynthesizedAudio(neuralResult.audioBytes, neuralResult.mimeType)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Neural audio playback failed, using local fallback", e)
                    speakWithAndroidFallback(cleanedText, speechRate, pitch)
                    return@launch
                } finally {
                    _ttsState.value = _ttsState.value.copy(
                        isGeneratingVoice = false,
                        isSpeaking = false
                    )
                }
            } else {
                _ttsState.value = _ttsState.value.copy(
                    isGeneratingVoice = false,
                    usingNeuralVoice = false
                )
                speakWithAndroidFallback(cleanedText, speechRate, pitch)
            }
        }
    }

    private data class NeuralAudioPayload(
        val audioBytes: ByteArray,
        val mimeType: String
    )

    private suspend fun synthesizeWithGeminiNeuralTts(spokenText: String): NeuralAudioPayload? {
        // Keep neural TTS snippets concise and expressive for natural human rhythm and low latency
        val boundedText = spokenText.take(MAX_NEURAL_TTS_CHARS)
        val prompt = """
            Speak the following message aloud in a warm, natural, friendly young Indian male voice, like a real close friend talking conversationally in Hindi/Hinglish with natural breathing, emotion, and human pacing. Read ONLY the exact message text below without adding extra commentary:

            $boundedText
        """.trimIndent()

        return withTimeout(NEURAL_TTS_TIMEOUT_MS) {
            val response = geminiTtsModel.generateContent(prompt)
            val audioParts = response.candidates
                .firstOrNull()
                ?.content
                ?.parts
                ?.filterIsInstance<InlineDataPart>()
                ?.filter { it.mimeType.startsWith("audio/", ignoreCase = true) }
                .orEmpty()

            if (audioParts.isEmpty()) return@withTimeout null

            val firstMime = audioParts.first().mimeType
            if (audioParts.size == 1) {
                NeuralAudioPayload(audioParts.first().inlineData, firstMime)
            } else {
                val totalSize = audioParts.sumOf { it.inlineData.size }
                val merged = ByteArray(totalSize)
                var offset = 0
                for (part in audioParts) {
                    part.inlineData.copyInto(merged, destinationOffset = offset)
                    offset += part.inlineData.size
                }
                NeuralAudioPayload(merged, firstMime)
            }
        }
    }

    private suspend fun playSynthesizedAudio(audioBytes: ByteArray, mimeType: String) {
        val lowerMime = mimeType.lowercase()
        val isRawPcm = lowerMime.contains("pcm") || lowerMime.contains("l16")
        if (isRawPcm) {
            val sampleRate = extractSampleRateFromMime(lowerMime)
            playPcmWithAudioTrack(audioBytes, sampleRate)
        } else {
            playEncodedAudioWithMediaPlayer(audioBytes, lowerMime)
        }
    }

    private fun extractSampleRateFromMime(mimeType: String): Int {
        val match = Regex("rate=(\\d+)").find(mimeType)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(8000, 48000) ?: 24000
    }

    private suspend fun playPcmWithAudioTrack(pcmBytes: ByteArray, sampleRateHz: Int) {
        withContext(Dispatchers.IO) {
            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuffer * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            activeAudioTrack = track
            try {
                track.play()
                val chunkSize = 4096
                var offset = 0
                while (offset < pcmBytes.size && isActive) {
                    val toWrite = minOf(chunkSize, pcmBytes.size - offset)
                    val written = track.write(pcmBytes, offset, toWrite)
                    if (written <= 0) break
                    offset += written
                }
                if (isActive) {
                    // Let remaining buffered frames finish smoothly
                    track.stop()
                }
            } finally {
                try {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                        track.flush()
                        track.stop()
                    }
                } catch (_: Exception) {
                }
                try {
                    track.release()
                } catch (_: Exception) {
                }
                if (activeAudioTrack === track) {
                    activeAudioTrack = null
                }
            }
        }
    }

    private suspend fun playEncodedAudioWithMediaPlayer(audioBytes: ByteArray, mimeType: String) {
        val extension = when {
            mimeType.contains("wav") -> "wav"
            mimeType.contains("ogg") || mimeType.contains("opus") -> "ogg"
            mimeType.contains("aac") || mimeType.contains("m4a") -> "m4a"
            else -> "mp3"
        }

        val tempFile = withContext(Dispatchers.IO) {
            File.createTempFile("munna_voice_", ".$extension", appContext.cacheDir).apply {
                writeBytes(audioBytes)
            }
        }

        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setDataSource(tempFile.absolutePath)
                    setOnCompletionListener {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                    setOnErrorListener { _, _, _ ->
                        if (continuation.isActive) continuation.resume(Unit)
                        true
                    }
                    prepare()
                    start()
                }
                activeMediaPlayer = player

                continuation.invokeOnCancellation {
                    releaseMediaPlayer(player)
                }
            }
        } finally {
            releaseMediaPlayer(activeMediaPlayer)
            activeMediaPlayer = null
            withContext(Dispatchers.IO) {
                try {
                    tempFile.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun releaseMediaPlayer(player: MediaPlayer?) {
        if (player == null) return
        try {
            if (player.isPlaying) {
                player.stop()
            }
        } catch (_: Exception) {
        }
        try {
            player.release()
        } catch (_: Exception) {
        }
    }

    private fun speakWithAndroidFallback(
        text: String,
        speechRate: Float,
        pitch: Float
    ) {
        val engine = androidTts ?: return
        try {
            // Slight warmth tuning so local TTS sounds closer to natural Indian conversation
            val naturalRate = (speechRate * 0.96f).coerceIn(0.65f, 1.45f)
            val naturalPitch = (pitch * 0.97f).coerceIn(0.75f, 1.35f)
            engine.setSpeechRate(naturalRate)
            engine.setPitch(naturalPitch)
            val params = Bundle()
            val utteranceId = UUID.randomUUID().toString()
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        } catch (e: Exception) {
            Log.e(TAG, "Error speaking text with fallback TTS", e)
            _ttsState.value = _ttsState.value.copy(
                isGeneratingVoice = false,
                isSpeaking = false
            )
        }
    }

    private fun sanitizeForNaturalSpeech(raw: String): String {
        return raw
            .replace(Regex("[*_`#~|•]+"), " ")
            .replace(Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun stop() {
        try {
            activeSpeechJob?.cancel()
            activeSpeechJob = null

            activeAudioTrack?.let { track ->
                try {
                    track.pause()
                    track.flush()
                    track.stop()
                } catch (_: Exception) {
                }
                try {
                    track.release()
                } catch (_: Exception) {
                }
            }
            activeAudioTrack = null

            releaseMediaPlayer(activeMediaPlayer)
            activeMediaPlayer = null

            androidTts?.stop()
            _ttsState.value = _ttsState.value.copy(
                isGeneratingVoice = false,
                isSpeaking = false
            )
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping TTS", e)
        }
    }

    fun shutdown() {
        try {
            stop()
            ttsScope.cancel()
            androidTts?.shutdown()
            androidTts = null
        } catch (e: Exception) {
            Log.w(TAG, "Error shutting down TTS", e)
        }
    }

    companion object {
        private const val TAG = "MunnaTtsManager"
        private const val NEURAL_TTS_MODEL = "gemini-3.1-flash-tts-preview"
        private const val NEURAL_TTS_TIMEOUT_MS = 12_000L
        private const val MAX_NEURAL_TTS_CHARS = 420
    }
}
