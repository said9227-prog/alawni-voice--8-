package com.example.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.command.CommandEngine
import com.example.command.CommandExecutionResult
import com.example.command.ContextualTranscriptAccumulator
import com.example.data.local.CommandAliasEntity
import com.example.data.local.SettingsRepository
import com.example.speech.AudioCaptureManager
import com.example.speech.ModelInstallStatus
import com.example.speech.MoonshineEngine
import com.example.speech.StreamingSessionHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

enum class VoiceAssistantState {
    IDLE,
    LISTENING,
    PROCESSING,
    EXECUTING,
    SUCCESS,
    ERROR
}

data class VoiceUiSnapshot(
    val state: VoiceAssistantState = VoiceAssistantState.IDLE,
    val statusDetail: String = "Tap mic to speak an English command",
    val lastRecognizedText: String = "",
    val lastCommandJson: String = "",
    val lastExecutionMessage: String = "",
    val lastSuccess: Boolean? = null,
    val livePartialText: String = "",
    val bufferedContextPrefix: String = "",
    val isStreamingActive: Boolean = false,
    val isAwaitingNextWord: Boolean = false
)

class VoiceSessionCoordinator(
    private val context: Context,
    private val audioCaptureManager: AudioCaptureManager,
    private val moonshineEngine: MoonshineEngine,
    private val commandEngine: CommandEngine,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val accumulator = ContextualTranscriptAccumulator()

    private val _uiSnapshot = MutableStateFlow(VoiceUiSnapshot())
    val uiSnapshot: StateFlow<VoiceUiSnapshot> = _uiSnapshot.asStateFlow()

    val amplitude: StateFlow<Float> = audioCaptureManager.amplitude

    private var resetJob: Job? = null
    private var contextExpiryJob: Job? = null
    private var activeStreamSession: StreamingSessionHandle? = null
    private var cachedAliases: List<CommandAliasEntity> = emptyList()

    @Volatile
    private var awaitingContinuationFlag: Boolean = false

    fun onVoiceTriggerTapped() {
        when (_uiSnapshot.value.state) {
            VoiceAssistantState.IDLE,
            VoiceAssistantState.SUCCESS,
            VoiceAssistantState.ERROR -> startListening()
            VoiceAssistantState.LISTENING -> stopAndProcess()
            VoiceAssistantState.PROCESSING,
            VoiceAssistantState.EXECUTING -> {
                // Ignore rapid taps while finalizing inference or executing action
            }
        }
    }

    fun startListening() {
        resetJob?.cancel()
        contextExpiryJob?.cancel()

        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            setErrorState("Microphone permission required. Grant RECORD_AUDIO in Permissions.")
            return
        }

        if (!moonshineEngine.modelStatus.value.let {
                it == ModelInstallStatus.READY_LOADED ||
                    it == ModelInstallStatus.READY_UNLOADED
            }
        ) {
            moonshineEngine.refreshInstallState()
            if (moonshineEngine.modelStatus.value == ModelInstallStatus.NOT_INSTALLED) {
                setErrorState("Model not installed. Download Moonshine Tiny Streaming in AI Model Manager.")
                return
            }
        }

        val activePrefix = accumulator.getActivePendingPrefix().orEmpty()
        awaitingContinuationFlag = activePrefix.isNotBlank()

        _uiSnapshot.value = _uiSnapshot.value.copy(
            state = VoiceAssistantState.LISTENING,
            statusDetail = if (activePrefix.isNotBlank()) {
                "Listening after \"$activePrefix\"... say target word"
            } else {
                "Listening live... speak your command"
            },
            livePartialText = activePrefix,
            bufferedContextPrefix = activePrefix,
            isStreamingActive = false,
            isAwaitingNextWord = activePrefix.isNotBlank()
        )

        scope.launch {
            val settings = settingsRepository.settingsFlow.first()
            cachedAliases = commandEngine.getAllAliases()
            moonshineEngine.updateRuntimeConfig(
                cpuThreads = settings.cpuThreads,
                autoUnloadSeconds = settings.autoUnloadSeconds,
                preferredModelVariant = settings.preferredModelVariant
            )

            val streamResult = moonshineEngine.startStreamingSession(
                onPartialText = { partial ->
                    scope.launch {
                        if (_uiSnapshot.value.state != VoiceAssistantState.LISTENING) return@launch
                        val preview = accumulator.previewCombinedText(partial)
                        val incomplete = accumulator.isIncompleteCommandPrefix(preview, cachedAliases)
                        awaitingContinuationFlag = incomplete
                        _uiSnapshot.value = _uiSnapshot.value.copy(
                            livePartialText = preview,
                            isAwaitingNextWord = incomplete,
                            statusDetail = if (incomplete) {
                                "Heard \"$preview\" — waiting for next word..."
                            } else {
                                "Streaming: \"$preview\""
                            }
                        )
                    }
                },
                onSegmentCompleted = { segment ->
                    scope.launch {
                        if (_uiSnapshot.value.state != VoiceAssistantState.LISTENING) return@launch
                        val preview = accumulator.previewCombinedText(segment)
                        awaitingContinuationFlag = accumulator.isIncompleteCommandPrefix(preview, cachedAliases)
                    }
                }
            )

            if (_uiSnapshot.value.state != VoiceAssistantState.LISTENING) {
                streamResult.getOrNull()?.let { moonshineEngine.cancelStreamingSession(it) }
                return@launch
            }

            val streamSession = streamResult.getOrNull()
            activeStreamSession = streamSession
            _uiSnapshot.value = _uiSnapshot.value.copy(isStreamingActive = streamSession != null)

            audioCaptureManager.startCapture(
                scope = scope,
                silenceAutoStop = settings.silenceAutoStop,
                onAutoSilenceDetected = {
                    scope.launch {
                        if (_uiSnapshot.value.state == VoiceAssistantState.LISTENING) {
                            stopAndProcess()
                        }
                    }
                },
                onError = { err ->
                    scope.launch {
                        activeStreamSession?.let { moonshineEngine.cancelStreamingSession(it) }
                        activeStreamSession = null
                        setErrorState(err)
                    }
                },
                onAudioChunk = if (streamSession != null) {
                    { chunk -> moonshineEngine.feedAudioChunk(streamSession, chunk) }
                } else null,
                isAwaitingContinuation = {
                    awaitingContinuationFlag || accumulator.getActivePendingPrefix() != null
                }
            )
        }
    }

    fun stopAndProcess() {
        if (_uiSnapshot.value.state != VoiceAssistantState.LISTENING) return
        val samples = audioCaptureManager.stopAndTakeAudio()
        val session = activeStreamSession
        activeStreamSession = null
        awaitingContinuationFlag = false

        if (session == null && samples.size < AudioCaptureManager.SAMPLE_RATE / 4) {
            setErrorState("Recording too short. Speak clearly after tapping.")
            return
        }

        _uiSnapshot.value = _uiSnapshot.value.copy(
            state = VoiceAssistantState.PROCESSING,
            statusDetail = if (session != null) "Finalizing streaming transcript..." else "Transcribing offline...",
            isStreamingActive = false
        )

        scope.launch {
            val transcription = if (session != null) {
                val streamRes = moonshineEngine.finishStreamingSession(session)
                val streamText = streamRes.getOrNull()?.text.orEmpty()
                if (streamText.isBlank() && samples.size >= AudioCaptureManager.SAMPLE_RATE / 4) {
                    moonshineEngine.transcribeOffline(samples)
                } else {
                    streamRes
                }
            } else {
                moonshineEngine.transcribeOffline(samples)
            }

            transcription.fold(
                onSuccess = { res ->
                    if (res.text.isBlank()) {
                        setErrorState("Could not recognize speech. Please try again.")
                        return@launch
                    }
                    handleRecognizedTranscript(res.text, res.confidence, res.recognitionTimeMs)
                },
                onFailure = { err ->
                    setErrorState(err.message ?: "Transcription failed.")
                }
            )
        }
    }

    fun cancelListening() {
        audioCaptureManager.stopAndReleaseOnly()
        val session = activeStreamSession
        activeStreamSession = null
        awaitingContinuationFlag = false
        accumulator.clearPendingContext()
        contextExpiryJob?.cancel()
        if (session != null) {
            scope.launch { moonshineEngine.cancelStreamingSession(session) }
        }
        _uiSnapshot.value = _uiSnapshot.value.copy(
            state = VoiceAssistantState.IDLE,
            statusDetail = "Cancelled. Tap mic to speak.",
            livePartialText = "",
            bufferedContextPrefix = "",
            isStreamingActive = false,
            isAwaitingNextWord = false
        )
    }

    fun clearPendingContext() {
        contextExpiryJob?.cancel()
        accumulator.clearPendingContext()
        _uiSnapshot.value = _uiSnapshot.value.copy(
            bufferedContextPrefix = "",
            isAwaitingNextWord = false,
            statusDetail = "Tap mic to speak an English command"
        )
    }

    fun simulateTypedCommand(text: String) {
        scope.launch {
            handleRecognizedTranscript(
                recognizedText = text,
                confidence = 1.0f,
                recognitionTimeMs = 1L
            )
        }
    }

    private suspend fun handleRecognizedTranscript(
        recognizedText: String,
        confidence: Float,
        recognitionTimeMs: Long
    ) {
        val aliases = commandEngine.getAllAliases()
        cachedAliases = aliases
        val resolution = accumulator.resolve(
            utteranceText = recognizedText,
            aliases = aliases,
            parser = commandEngine.getParser(),
            asrConfidence = confidence
        )

        if (resolution.awaitingContinuation) {
            val held = resolution.heldPrefix.orEmpty()
            _uiSnapshot.value = _uiSnapshot.value.copy(
                state = VoiceAssistantState.IDLE,
                statusDetail = "Held \"$held\" — tap mic & say target word (e.g. Camera)",
                lastRecognizedText = held,
                livePartialText = "",
                bufferedContextPrefix = held,
                isStreamingActive = false,
                isAwaitingNextWord = true
            )
            scheduleContextExpiration()
            return
        }

        contextExpiryJob?.cancel()
        val finalText = resolution.combinedText

        _uiSnapshot.value = _uiSnapshot.value.copy(
            state = VoiceAssistantState.EXECUTING,
            statusDetail = "Executing: \"$finalText\"",
            lastRecognizedText = finalText,
            livePartialText = "",
            bufferedContextPrefix = "",
            isStreamingActive = false,
            isAwaitingNextWord = false
        )

        val execResult: CommandExecutionResult = commandEngine.executeResolvedCommand(
            recognizedText = finalText,
            parsed = resolution.parsedCommand,
            recognitionTimeMs = recognitionTimeMs
        )

        if (execResult.success) {
            setSuccessState(
                recognizedText = finalText,
                json = execResult.parsedCommand?.jsonPayload ?: "{}",
                message = execResult.message
            )
        } else {
            setErrorState(
                message = execResult.message,
                recognizedText = finalText,
                json = execResult.parsedCommand?.jsonPayload ?: "{}"
            )
        }
    }

    private fun scheduleContextExpiration() {
        contextExpiryJob?.cancel()
        contextExpiryJob = scope.launch {
            delay(ContextualTranscriptAccumulator.DEFAULT_CONTEXT_WINDOW_MS)
            if (accumulator.getActivePendingPrefix() == null && _uiSnapshot.value.state == VoiceAssistantState.IDLE) {
                _uiSnapshot.value = _uiSnapshot.value.copy(
                    bufferedContextPrefix = "",
                    isAwaitingNextWord = false,
                    statusDetail = "Tap mic to speak an English command"
                )
            }
        }
    }

    private fun setSuccessState(recognizedText: String, json: String, message: String) {
        _uiSnapshot.value = VoiceUiSnapshot(
            state = VoiceAssistantState.SUCCESS,
            statusDetail = message,
            lastRecognizedText = recognizedText,
            lastCommandJson = json,
            lastExecutionMessage = message,
            lastSuccess = true,
            livePartialText = "",
            bufferedContextPrefix = "",
            isStreamingActive = false,
            isAwaitingNextWord = false
        )
        scheduleReturnToIdle()
    }

    private fun setErrorState(
        message: String,
        recognizedText: String = _uiSnapshot.value.lastRecognizedText,
        json: String = _uiSnapshot.value.lastCommandJson
    ) {
        _uiSnapshot.value = VoiceUiSnapshot(
            state = VoiceAssistantState.ERROR,
            statusDetail = message,
            lastRecognizedText = recognizedText,
            lastCommandJson = json,
            lastExecutionMessage = message,
            lastSuccess = false,
            livePartialText = "",
            bufferedContextPrefix = accumulator.getActivePendingPrefix().orEmpty(),
            isStreamingActive = false,
            isAwaitingNextWord = accumulator.getActivePendingPrefix() != null
        )
        scheduleReturnToIdle()
    }

    private fun scheduleReturnToIdle() {
        resetJob?.cancel()
        resetJob = scope.launch {
            delay(2_400L)
            val held = accumulator.getActivePendingPrefix().orEmpty()
            _uiSnapshot.value = _uiSnapshot.value.copy(
                state = VoiceAssistantState.IDLE,
                statusDetail = if (held.isNotBlank()) {
                    "Held \"$held\" — tap mic & say target word"
                } else {
                    "Tap mic to speak an English command"
                },
                bufferedContextPrefix = held,
                isAwaitingNextWord = held.isNotBlank()
            )
        }
    }
}
