package com.example.speech

import ai.moonshine.voice.JNI
import ai.moonshine.voice.TranscriptEvent
import ai.moonshine.voice.TranscriptEventListener
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriberOption
import android.os.SystemClock
import com.example.command.ContextualTranscriptAccumulator
import com.example.performance.PerformanceTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.function.Consumer

data class TranscriptionResult(
    val text: String,
    val confidence: Float,
    val recognitionTimeMs: Long,
    val audioProcessingTimeMs: Long
)

class StreamingSessionHandle internal constructor(
    internal val streamId: Int,
    internal val consumer: Consumer<TranscriptEvent>,
    internal val orderedSegments: LinkedHashMap<Long, String>,
    internal val startedAtMs: Long,
    internal val lock: Any = Any()
) {
    @Volatile
    internal var active: Boolean = true
}

class MoonshineEngine(
    private val storageManager: ModelStorageManager,
    private val performanceTracker: PerformanceTracker
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private var transcriber: Transcriber? = null
    private var loadedVariant: ModelVariant? = null
    private var unloadJob: Job? = null
    private var configuredAutoUnloadSeconds: Int = 90
    private var preferredVariant: ModelVariant = ModelVariant.TINY_STREAMING

    @Volatile
    private var keytermBoostEnabled: Boolean = true
    @Volatile
    private var keytermBoostStrength: Float = 2.0f
    @Volatile
    private var configuredKeyterms: List<String> = emptyList()

    private val _modelStatus = MutableStateFlow(
        if (storageManager.hasAllRequiredFiles()) ModelInstallStatus.READY_UNLOADED
        else ModelInstallStatus.NOT_INSTALLED
    )
    val modelStatus: StateFlow<ModelInstallStatus> = _modelStatus.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _activeVariant = MutableStateFlow<ModelVariant?>(
        storageManager.resolveBestInstalledVariant(preferredVariant)
    )
    val activeVariant: StateFlow<ModelVariant?> = _activeVariant.asStateFlow()

    private val _keytermsActiveOnEngine = MutableStateFlow(false)
    val keytermsActiveOnEngine: StateFlow<Boolean> = _keytermsActiveOnEngine.asStateFlow()

    private val _activeKeytermsCount = MutableStateFlow(0)
    val activeKeytermsCount: StateFlow<Int> = _activeKeytermsCount.asStateFlow()

    fun refreshInstallState() {
        if (_modelStatus.value == ModelInstallStatus.LOADING ||
            _modelStatus.value == ModelInstallStatus.DOWNLOADING ||
            _modelStatus.value == ModelInstallStatus.VERIFYING
        ) return

        val loaded = transcriber?.isLoaded == true
        val resolved = if (loaded) loadedVariant else storageManager.resolveBestInstalledVariant(preferredVariant)
        _activeVariant.value = resolved
        _keytermsActiveOnEngine.value = loaded && loadedVariant?.supportsKeyterms == true &&
            keytermBoostEnabled && configuredKeyterms.isNotEmpty()
        _modelStatus.value = when {
            loaded -> ModelInstallStatus.READY_LOADED
            resolved != null -> ModelInstallStatus.READY_UNLOADED
            else -> ModelInstallStatus.NOT_INSTALLED
        }
    }

    fun updateRuntimeConfig(
        @Suppress("UNUSED_PARAMETER") cpuThreads: Int,
        autoUnloadSeconds: Int,
        preferredModelVariant: ModelVariant = preferredVariant
    ) {
        val variantChanged = preferredModelVariant != preferredVariant
        configuredAutoUnloadSeconds = autoUnloadSeconds.coerceIn(30, 600)
        preferredVariant = preferredModelVariant
        if (variantChanged && transcriber?.isLoaded == true && loadedVariant != preferredModelVariant &&
            storageManager.hasAllRequiredFiles(preferredModelVariant)
        ) {
            engineScope.launch { unloadModel() }
        } else {
            refreshInstallState()
        }
    }

    fun updateKeytermsConfig(terms: List<String>, enabled: Boolean, boostStrength: Float) {
        val sanitized = sanitizeKeyterms(terms)
        configuredKeyterms = sanitized
        keytermBoostEnabled = enabled
        keytermBoostStrength = boostStrength.coerceIn(0.5f, 5.0f)
        _activeKeytermsCount.value = if (enabled) sanitized.size else 0

        engineScope.launch {
            mutex.withLock {
                applyKeytermsIfStreamingLoaded()
            }
        }
    }

    suspend fun ensureLoaded(): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val targetVariant = storageManager.resolveBestInstalledVariant(preferredVariant)
            if (transcriber?.isLoaded == true && loadedVariant == targetVariant) {
                _modelStatus.value = ModelInstallStatus.READY_LOADED
                applyKeytermsIfStreamingLoaded()
                scheduleAutoUnload()
                return@withContext Result.success(Unit)
            }

            if (transcriber?.isLoaded == true && loadedVariant != targetVariant) {
                runCatching { transcriber?.close() }
                transcriber = null
                loadedVariant = null
            }

            if (targetVariant == null) {
                _modelStatus.value = ModelInstallStatus.NOT_INSTALLED
                val msg = "No Moonshine model is installed. Open AI Model Manager to download or import one."
                _lastError.value = msg
                return@withContext Result.failure(IllegalStateException(msg))
            }

            _modelStatus.value = ModelInstallStatus.LOADING
            _lastError.value = null
            val startMs = SystemClock.elapsedRealtime()

            try {
                val report = storageManager.verifyInternalModel(targetVariant)
                if (!report.isValid) {
                    _modelStatus.value = ModelInstallStatus.ERROR
                    _lastError.value = report.summary
                    return@withContext Result.failure(IllegalStateException(report.summary))
                }

                val instance = loadVariantWithFallbacks(targetVariant)
                transcriber = instance
                loadedVariant = targetVariant
                _activeVariant.value = targetVariant
                applyKeytermsIfStreamingLoaded()

                val loadDuration = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                performanceTracker.recordModelLoadTime(loadDuration)
                _modelStatus.value = ModelInstallStatus.READY_LOADED
                scheduleAutoUnload()
                Result.success(Unit)
            } catch (t: Throwable) {
                transcriber?.let { runCatching { it.close() } }
                transcriber = null
                loadedVariant = null
                _keytermsActiveOnEngine.value = false
                _modelStatus.value = ModelInstallStatus.ERROR
                val msg = "Failed to load ${targetVariant.displayName}: ${t.message ?: t::class.java.simpleName}"
                _lastError.value = msg
                Result.failure(IllegalStateException(msg, t))
            }
        }
    }

    private fun loadVariantWithFallbacks(variant: ModelVariant): Transcriber {
        val candidateDirs = (
            listOf(storageManager.resolveActiveModelDirectory(variant)) +
                storageManager.getCandidateDirectoriesForInference(variant)
            ).distinctBy { it.absolutePath }

        val errors = mutableListOf<String>()

        // Stage 1: Direct file loading (required for Streaming, fastest zero-copy mmap for Standard)
        val optionSets: List<List<TranscriberOption>> = if (variant.supportsKeyterms && keytermBoostEnabled) {
            listOf(
                listOf(TranscriberOption("keyterm_boost", String.format("%.2f", keytermBoostStrength))),
                emptyList()
            )
        } else {
            listOf(emptyList())
        }

        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            for (opts in optionSets) {
                val candidate = if (opts.isEmpty()) Transcriber() else Transcriber(opts)
                try {
                    candidate.loadFromFiles(dir.absolutePath, variant.archCode)
                    if (candidate.isLoaded) return candidate
                    runCatching { candidate.close() }
                    errors.add("files(${dir.name}): isLoaded=false")
                } catch (t: Throwable) {
                    runCatching { candidate.close() }
                    errors.add("files(${dir.absolutePath}): ${t.message ?: t::class.java.simpleName}")
                }
            }
        }

        // Streaming models cannot use loadFromMemory in moonshine-voice:0.1.6
        if (variant == ModelVariant.TINY_STANDARD) {
            for (dir in candidateDirs) {
                val enc = File(dir, "encoder_model.ort")
                val dec = File(dir, "decoder_model_merged.ort")
                val tok = File(dir, "tokenizer.bin")
                if (!storageManager.isValidModelFile(enc, "encoder_model.ort") ||
                    !storageManager.isValidModelFile(dec, "decoder_model_merged.ort") ||
                    !storageManager.isValidModelFile(tok, "tokenizer.bin")
                ) {
                    continue
                }
                val candidate = Transcriber()
                try {
                    candidate.loadFromMemory(
                        enc.readBytes(),
                        dec.readBytes(),
                        tok.readBytes(),
                        JNI.MOONSHINE_MODEL_ARCH_TINY
                    )
                    if (candidate.isLoaded) return candidate
                    runCatching { candidate.close() }
                    errors.add("memory(${dir.name}): isLoaded=false")
                } catch (t: Throwable) {
                    runCatching { candidate.close() }
                    errors.add("memory(${dir.absolutePath}): ${t.message ?: t::class.java.simpleName}")
                }
            }

            val mediaBytes = storageManager.readRequiredBytesFromMediaStore()
            if (mediaBytes != null) {
                val candidate = Transcriber()
                try {
                    candidate.loadFromMemory(
                        mediaBytes.first,
                        mediaBytes.second,
                        mediaBytes.third,
                        JNI.MOONSHINE_MODEL_ARCH_TINY
                    )
                    if (candidate.isLoaded) return candidate
                    runCatching { candidate.close() }
                    errors.add("mediastore: isLoaded=false")
                } catch (t: Throwable) {
                    runCatching { candidate.close() }
                    errors.add("mediastore: ${t.message ?: t::class.java.simpleName}")
                }
            }
        }

        val diagnostics = candidateDirs.joinToString(" | ") {
            storageManager.inspectDirectoryDiagnostics(it, variant)
        }
        throw IllegalStateException("${errors.joinToString("; ")} — [$diagnostics]")
    }

    private fun applyKeytermsIfStreamingLoaded() {
        val active = transcriber ?: run {
            _keytermsActiveOnEngine.value = false
            return
        }
        if (!active.isLoaded || loadedVariant?.supportsKeyterms != true) {
            _keytermsActiveOnEngine.value = false
            return
        }
        val toApply = if (keytermBoostEnabled) configuredKeyterms else emptyList()
        runCatching {
            active.setKeyterms(toApply)
            _keytermsActiveOnEngine.value = keytermBoostEnabled && toApply.isNotEmpty()
        }.onFailure {
            _keytermsActiveOnEngine.value = false
        }
    }

    suspend fun startStreamingSession(
        onPartialText: (String) -> Unit,
        onSegmentCompleted: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ): Result<StreamingSessionHandle> {
        unloadJob?.cancel()
        val loadRes = ensureLoaded()
        if (loadRes.isFailure) {
            return Result.failure(loadRes.exceptionOrNull() ?: IllegalStateException("Model not loaded"))
        }

        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val active = transcriber ?: return@withContext Result.failure(
                    IllegalStateException("Transcriber unavailable")
                )
                try {
                    unloadJob?.cancel()
                    active.setUpdateInterval(0.35)
                    val streamId = active.createStream()
                    val segments = LinkedHashMap<Long, String>()

                    val visitor = object : TranscriptEventListener() {
                        private fun updateLine(id: Long, text: String?) {
                            val clean = text?.trim().orEmpty()
                            if (clean.isNotEmpty() || segments.containsKey(id)) {
                                segments[id] = clean
                            }
                            val combined = ContextualTranscriptAccumulator.combineOrderedSegments(segments.values)
                            if (combined.isNotBlank()) {
                                onPartialText(combined)
                            }
                        }

                        override fun onLineStarted(event: TranscriptEvent.LineStarted) {
                            if (event.streamHandle != streamId) return
                            updateLine(event.line.id, event.line.text)
                        }

                        override fun onLineUpdated(event: TranscriptEvent.LineUpdated) {
                            if (event.streamHandle != streamId) return
                            updateLine(event.line.id, event.line.text)
                        }

                        override fun onLineTextChanged(event: TranscriptEvent.LineTextChanged) {
                            if (event.streamHandle != streamId) return
                            updateLine(event.line.id, event.line.text)
                        }

                        override fun onLineCompleted(event: TranscriptEvent.LineCompleted) {
                            if (event.streamHandle != streamId) return
                            updateLine(event.line.id, event.line.text)
                            val completedLine = event.line.text?.trim().orEmpty()
                            if (completedLine.isNotBlank()) {
                                onSegmentCompleted(completedLine)
                            }
                        }

                        override fun onError(event: TranscriptEvent.Error) {
                            if (event.streamHandle != streamId) return
                            onError(event.cause?.message ?: "Streaming recognition error")
                        }
                    }

                    val consumer = Consumer<TranscriptEvent> { event -> event.accept(visitor) }
                    active.addListener(consumer)
                    active.startStream(streamId)
                    Result.success(
                        StreamingSessionHandle(
                            streamId = streamId,
                            consumer = consumer,
                            orderedSegments = segments,
                            startedAtMs = SystemClock.elapsedRealtime()
                        )
                    )
                } catch (t: Throwable) {
                    Result.failure(IllegalStateException("Failed to start stream: ${t.message ?: t::class.java.simpleName}", t))
                }
            }
        }
    }

    fun feedAudioChunk(
        session: StreamingSessionHandle,
        samples: FloatArray,
        sampleRate: Int = AudioCaptureManager.SAMPLE_RATE
    ) {
        if (!session.active || samples.isEmpty()) return
        synchronized(session.lock) {
            if (!session.active) return
            val active = transcriber ?: return
            if (!active.isLoaded) return
            runCatching {
                active.addAudioToStream(session.streamId, samples, sampleRate)
            }
        }
    }

    suspend fun finishStreamingSession(session: StreamingSessionHandle): Result<TranscriptionResult> =
        withContext(Dispatchers.IO) {
            val active = transcriber ?: return@withContext Result.failure(
                IllegalStateException("Transcriber unavailable")
            )
            val recStart = SystemClock.elapsedRealtime()
            val result = synchronized(session.lock) {
                session.active = false
                try {
                    active.stopStream(session.streamId)
                    val combined = ContextualTranscriptAccumulator.combineOrderedSegments(session.orderedSegments.values)
                    val recDuration = (SystemClock.elapsedRealtime() - recStart).coerceAtLeast(1L)
                    performanceTracker.recordRecognitionTime(recDuration)
                    Result.success(
                        TranscriptionResult(
                            text = combined,
                            confidence = if (combined.isBlank()) 0f else 0.94f,
                            recognitionTimeMs = recDuration,
                            audioProcessingTimeMs = 1L
                        )
                    )
                } catch (t: Throwable) {
                    Result.failure(IllegalStateException("Stream finish error: ${t.message ?: "unknown"}", t))
                } finally {
                    runCatching { active.removeListener(session.consumer) }
                    runCatching { active.freeStream(session.streamId) }
                }
            }
            scheduleAutoUnload()
            result
        }

    suspend fun cancelStreamingSession(session: StreamingSessionHandle) = withContext(Dispatchers.IO) {
        val active = transcriber ?: return@withContext
        synchronized(session.lock) {
            session.active = false
            runCatching { active.stopStream(session.streamId) }
            runCatching { active.removeListener(session.consumer) }
            runCatching { active.freeStream(session.streamId) }
        }
        scheduleAutoUnload()
    }

    suspend fun transcribeOffline(
        samples: FloatArray,
        sampleRate: Int = AudioCaptureManager.SAMPLE_RATE
    ): Result<TranscriptionResult> {
        if (samples.isEmpty()) {
            return Result.failure(IllegalArgumentException("No audio recorded. Please speak clearly after tapping."))
        }

        val audioProcStart = SystemClock.elapsedRealtime()
        val normalized = normalizeAudioGain(samples)
        val audioProcMs = (SystemClock.elapsedRealtime() - audioProcStart).coerceAtLeast(1L)
        performanceTracker.recordAudioProcessingTime(audioProcMs)

        val loadRes = ensureLoaded()
        if (loadRes.isFailure) {
            return Result.failure(loadRes.exceptionOrNull() ?: IllegalStateException("Model not loaded"))
        }

        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val active = transcriber ?: return@withContext Result.failure(
                    IllegalStateException("Transcriber unavailable")
                )
                val recStart = SystemClock.elapsedRealtime()
                try {
                    val transcript = active.transcribeWithoutStreaming(normalized, sampleRate)
                    val recDuration = (SystemClock.elapsedRealtime() - recStart).coerceAtLeast(1L)
                    performanceTracker.recordRecognitionTime(recDuration)
                    scheduleAutoUnload()

                    val text = transcript?.text()?.trim().orEmpty()
                    val latencyEstimateConfidence = if (text.isBlank()) 0f else 0.92f
                    Result.success(
                        TranscriptionResult(
                            text = text,
                            confidence = latencyEstimateConfidence,
                            recognitionTimeMs = recDuration,
                            audioProcessingTimeMs = audioProcMs
                        )
                    )
                } catch (t: Throwable) {
                    val msg = "Offline transcription error: ${t.message ?: "unknown"}"
                    _lastError.value = msg
                    Result.failure(IllegalStateException(msg, t))
                }
            }
        }
    }

    suspend fun unloadModel() {
        unloadJob?.cancel()
        unloadJob = null
        mutex.withLock {
            withContext(Dispatchers.IO) {
                transcriber?.let { runCatching { it.close() } }
                transcriber = null
                loadedVariant = null
                _keytermsActiveOnEngine.value = false
                refreshInstallState()
            }
        }
    }

    private fun scheduleAutoUnload() {
        unloadJob?.cancel()
        val delayMs = configuredAutoUnloadSeconds * 1000L
        unloadJob = engineScope.launch {
            delay(delayMs)
            unloadModel()
        }
    }

    private fun normalizeAudioGain(samples: FloatArray): FloatArray {
        var peak = 0f
        for (s in samples) {
            val abs = kotlin.math.abs(s)
            if (abs > peak) peak = abs
        }
        if (peak < 0.005f || peak >= 0.85f) return samples
        val gain = (0.85f / peak).coerceAtMost(6.0f)
        return FloatArray(samples.size) { i ->
            (samples[i] * gain).coerceIn(-1f, 1f)
        }
    }

    companion object {
        fun sanitizeKeyterms(rawTerms: List<String>): List<String> {
            val seen = LinkedHashSet<String>()
            val result = mutableListOf<String>()
            for (raw in rawTerms) {
                val cleaned = raw.replace(",", " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (cleaned.isNotBlank() && seen.add(cleaned.lowercase())) {
                    result.add(cleaned)
                }
            }
            return result
        }
    }
}
