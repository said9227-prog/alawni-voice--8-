package com.example.speech

import android.os.SystemClock
import com.example.performance.PerformanceTracker
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import kotlinx.coroutines.CancellationException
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

data class TranscriptionResult(
    val text: String,
    val confidence: Float,
    val recognitionTimeMs: Long,
    val audioProcessingTimeMs: Long
)

class ParakeetEngine(
    private val storageManager: ModelStorageManager,
    private val performanceTracker: PerformanceTracker
) {
    companion object {
        private const val PARSER_CONFIDENCE_HINT = 0.80f

        fun sanitizeKeyterms(terms: List<String>): List<String> {
            val seen = mutableSetOf<String>()
            return terms.map { it.replace(",", " ").replace(Regex("\\s+"), " ").trim() }
                .filter { it.isNotBlank() && seen.add(it.lowercase()) }
                .take(100)
        }
    }

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var recognizer: OfflineRecognizer? = null
    private var unloadJob: Job? = null
    private var cpuThreads = 2
    private var autoUnloadSeconds = 90

    private val _modelStatus = MutableStateFlow(
        if (storageManager.hasAllRequiredFiles()) ModelInstallStatus.READY_UNLOADED
        else ModelInstallStatus.NOT_INSTALLED
    )
    val modelStatus: StateFlow<ModelInstallStatus> = _modelStatus.asStateFlow()
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()
    private val _activeVariant = MutableStateFlow<ModelVariant?>(
        if (storageManager.hasAllRequiredFiles()) ModelVariant.PARAKEET else null
    )
    val activeVariant: StateFlow<ModelVariant?> = _activeVariant.asStateFlow()
    private val _keytermsActiveOnEngine = MutableStateFlow(false)
    val keytermsActiveOnEngine: StateFlow<Boolean> = _keytermsActiveOnEngine.asStateFlow()
    private val _activeKeytermsCount = MutableStateFlow(0)
    val activeKeytermsCount: StateFlow<Int> = _activeKeytermsCount.asStateFlow()

    fun updateRuntimeConfig(
        cpuThreads: Int,
        autoUnloadSeconds: Int,
        @Suppress("UNUSED_PARAMETER") preferredModelVariant: ModelVariant = ModelVariant.PARAKEET
    ) {
        val newThreads = cpuThreads.coerceIn(1, 2)
        val mustReload = newThreads != this.cpuThreads && recognizer != null
        this.cpuThreads = newThreads
        this.autoUnloadSeconds = autoUnloadSeconds.coerceIn(30, 600)
        if (mustReload) scope.launch { unloadModel() } else refreshInstallState()
    }

    fun updateKeytermsConfig(
        @Suppress("UNUSED_PARAMETER") terms: List<String>,
        @Suppress("UNUSED_PARAMETER") enabled: Boolean,
        @Suppress("UNUSED_PARAMETER") boostStrength: Float
    ) {
        // Parakeet's current package is used with greedy_search; no unverified hotword
        // tokenizer or unsupported boosting behavior is exposed as a working feature.
        _activeKeytermsCount.value = 0
        _keytermsActiveOnEngine.value = false
    }

    fun refreshInstallState() {
        if (_modelStatus.value in listOf(
                ModelInstallStatus.LOADING,
                ModelInstallStatus.DOWNLOADING,
                ModelInstallStatus.VERIFYING
            )
        ) return
        val installed = storageManager.hasAllRequiredFiles(ModelVariant.PARAKEET)
        _activeVariant.value = if (installed) ModelVariant.PARAKEET else null
        _modelStatus.value = when {
            recognizer != null -> ModelInstallStatus.READY_LOADED
            installed -> ModelInstallStatus.READY_UNLOADED
            else -> ModelInstallStatus.NOT_INSTALLED
        }
    }

    suspend fun ensureLoaded(): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (recognizer != null) {
                _modelStatus.value = ModelInstallStatus.READY_LOADED
                scheduleAutoUnload()
                return@withContext Result.success(Unit)
            }
            _modelStatus.value = ModelInstallStatus.LOADING
            _lastError.value = null
            val started = SystemClock.elapsedRealtime()
            try {
                val report = storageManager.verifyInternalModel(ModelVariant.PARAKEET)
                if (!report.isValid) throw IllegalStateException(report.summary)

                val dir = storageManager.getInternalModelDir(ModelVariant.PARAKEET)
                val modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = File(dir, "encoder.int8.onnx").absolutePath,
                        decoder = File(dir, "decoder.int8.onnx").absolutePath,
                        joiner = File(dir, "joiner.int8.onnx").absolutePath
                    ),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = cpuThreads,
                    provider = "cpu",
                    modelType = "nemo_transducer"
                )
                val config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
                    modelConfig = modelConfig,
                    decodingMethod = "greedy_search"
                )
                recognizer = OfflineRecognizer(config = config)
                performanceTracker.recordModelLoadTime(
                    (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
                )
                _modelStatus.value = ModelInstallStatus.READY_LOADED
                scheduleAutoUnload()
                Result.success(Unit)
            } catch (cancel: CancellationException) {
                runCatching { recognizer?.release() }
                recognizer = null
                _modelStatus.value = ModelInstallStatus.READY_UNLOADED
                throw cancel
            } catch (t: Throwable) {
                runCatching { recognizer?.release() }
                recognizer = null
                _modelStatus.value = ModelInstallStatus.ERROR
                val message = "Parakeet load failed: ${t.message ?: t.javaClass.simpleName}"
                _lastError.value = message
                Result.failure(IllegalStateException(message, t))
            }
        }
    }

    suspend fun transcribeOffline(samples: FloatArray): Result<TranscriptionResult> {
        if (samples.size < 4_000) {
            return Result.failure(IllegalArgumentException("Recording too short"))
        }
        val loadResult = ensureLoaded()
        if (loadResult.isFailure) return Result.failure(loadResult.exceptionOrNull()!!)

        return try {
            withContext(Dispatchers.Default) {
                mutex.withLock {
                    val active = recognizer
                        ?: throw IllegalStateException("Parakeet recognizer is not loaded")
                    unloadJob?.cancel()
                    val started = SystemClock.elapsedRealtime()
                    val stream = active.createStream()
                    try {
                        stream.acceptWaveform(samples, 16_000)
                        active.decode(stream)
                        val text = active.getResult(stream).text.trim()
                        val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
                        scheduleAutoUnload()
                        // Sherpa's offline result does not expose a calibrated confidence score.
                        Result.success(TranscriptionResult(text, PARSER_CONFIDENCE_HINT, elapsed, elapsed))
                    } finally {
                        stream.release()
                    }
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            _lastError.value = t.message
            Result.failure(t)
        }
    }

    suspend fun unloadModel() = mutex.withLock {
        withContext(Dispatchers.IO) {
            unloadJob?.cancel()
            unloadJob = null
            runCatching { recognizer?.release() }
            recognizer = null
            _keytermsActiveOnEngine.value = false
            _modelStatus.value = if (storageManager.hasAllRequiredFiles()) {
                ModelInstallStatus.READY_UNLOADED
            } else {
                ModelInstallStatus.NOT_INSTALLED
            }
        }
    }

    private fun scheduleAutoUnload() {
        unloadJob?.cancel()
        unloadJob = scope.launch {
            delay(autoUnloadSeconds * 1_000L)
            mutex.withLock {
                runCatching { recognizer?.release() }
                recognizer = null
                _keytermsActiveOnEngine.value = false
                _modelStatus.value = if (storageManager.hasAllRequiredFiles()) {
                    ModelInstallStatus.READY_UNLOADED
                } else {
                    ModelInstallStatus.NOT_INSTALLED
                }
                unloadJob = null
            }
        }
    }
}
