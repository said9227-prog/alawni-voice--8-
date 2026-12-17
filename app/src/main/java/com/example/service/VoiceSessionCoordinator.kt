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
import com.example.speech.ParakeetEngine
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

enum class VoiceAssistantState { IDLE, LISTENING, PROCESSING, EXECUTING, SUCCESS, ERROR }
data class VoiceUiSnapshot(
 val state:VoiceAssistantState=VoiceAssistantState.IDLE,
 val statusDetail:String="Tap mic to speak an English command",
 val lastRecognizedText:String="",val lastCommandJson:String="",val lastExecutionMessage:String="",
 val lastSuccess:Boolean?=null,val livePartialText:String="",val bufferedContextPrefix:String="",
 val isStreamingActive:Boolean=false,val isAwaitingNextWord:Boolean=false
)
class VoiceSessionCoordinator(
 private val context:Context,private val audioCaptureManager:AudioCaptureManager,
 private val parakeetEngine:ParakeetEngine,private val commandEngine:CommandEngine,
 private val settingsRepository:SettingsRepository
){
 private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
 private val accumulator=ContextualTranscriptAccumulator()
 private val _uiSnapshot=MutableStateFlow(VoiceUiSnapshot())
 val uiSnapshot:StateFlow<VoiceUiSnapshot> = _uiSnapshot.asStateFlow()
 val amplitude:StateFlow<Float> = audioCaptureManager.amplitude
 private var resetJob:Job?=null
 private var contextExpiryJob:Job?=null
 private var cachedAliases:List<CommandAliasEntity> = emptyList()

 fun onVoiceTriggerTapped(){when(_uiSnapshot.value.state){
  VoiceAssistantState.IDLE,VoiceAssistantState.SUCCESS,VoiceAssistantState.ERROR->startListening()
  VoiceAssistantState.LISTENING->stopAndProcess()
  else->Unit
 }}
 fun startListening(){
  resetJob?.cancel();contextExpiryJob?.cancel()
  if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){setErrorState("Microphone permission required. Grant RECORD_AUDIO in Permissions.");return}
  parakeetEngine.refreshInstallState()
  if(parakeetEngine.modelStatus.value==ModelInstallStatus.NOT_INSTALLED){setErrorState("Parakeet English model is not installed. Download it in AI Model Manager.");return}
  val prefix=accumulator.getActivePendingPrefix().orEmpty()
  _uiSnapshot.value=_uiSnapshot.value.copy(state=VoiceAssistantState.LISTENING,statusDetail=if(prefix.isBlank())"Recording English command. Parakeet transcribes after you stop." else "Listening after \"$prefix\"…",livePartialText=prefix,bufferedContextPrefix=prefix,isStreamingActive=false,isAwaitingNextWord=prefix.isNotBlank())
  scope.launch{
   val settings=settingsRepository.settingsFlow.first()
   cachedAliases=commandEngine.getAllAliases()
   parakeetEngine.updateRuntimeConfig(settings.cpuThreads,settings.autoUnloadSeconds,settings.preferredModelVariant)
   audioCaptureManager.startCapture(scope=scope,silenceAutoStop=settings.silenceAutoStop,
    onAutoSilenceDetected={if(_uiSnapshot.value.state==VoiceAssistantState.LISTENING)stopAndProcess()},
    onError={setErrorState(it)},onAudioChunk=null,
    isAwaitingContinuation={accumulator.getActivePendingPrefix()!=null})
  }
 }
 fun stopAndProcess(){
  if(_uiSnapshot.value.state!=VoiceAssistantState.LISTENING)return
  val samples=audioCaptureManager.stopAndTakeAudio()
  if(samples.size<AudioCaptureManager.SAMPLE_RATE/4){setErrorState("Recording too short. Speak clearly after tapping.");return}
  _uiSnapshot.value=_uiSnapshot.value.copy(state=VoiceAssistantState.PROCESSING,statusDetail="Parakeet is transcribing offline…",isStreamingActive=false)
  scope.launch{parakeetEngine.transcribeOffline(samples).fold(
   onSuccess={r->if(r.text.isBlank())setErrorState("Could not recognize speech. Please try again.")else handleRecognizedTranscript(r.text,r.confidence,r.recognitionTimeMs)},
   onFailure={setErrorState(it.message ?: "Parakeet transcription failed.")})}
 }
 fun cancelListening(){audioCaptureManager.stopAndReleaseOnly();accumulator.clearPendingContext();contextExpiryJob?.cancel();_uiSnapshot.value=_uiSnapshot.value.copy(state=VoiceAssistantState.IDLE,statusDetail="Cancelled. Tap mic to speak.",livePartialText="",bufferedContextPrefix="",isStreamingActive=false,isAwaitingNextWord=false)}
 fun clearPendingContext(){contextExpiryJob?.cancel();accumulator.clearPendingContext();_uiSnapshot.value=_uiSnapshot.value.copy(bufferedContextPrefix="",isAwaitingNextWord=false,statusDetail="Tap mic to speak an English command")}
 fun simulateTypedCommand(text:String){scope.launch{handleRecognizedTranscript(text,1f,1L)}}
 private suspend fun handleRecognizedTranscript(text:String,confidence:Float,timeMs:Long){
  val aliases=commandEngine.getAllAliases();cachedAliases=aliases
  val resolution=accumulator.resolve(text,aliases,commandEngine.getParser(),confidence)
  if(resolution.awaitingContinuation){val held=resolution.heldPrefix.orEmpty();_uiSnapshot.value=_uiSnapshot.value.copy(state=VoiceAssistantState.IDLE,statusDetail="Held \"$held\" — tap mic & say target word (e.g. Camera)",lastRecognizedText=held,livePartialText="",bufferedContextPrefix=held,isStreamingActive=false,isAwaitingNextWord=true);scheduleContextExpiration();return}
  contextExpiryJob?.cancel();val finalText=resolution.combinedText
  _uiSnapshot.value=_uiSnapshot.value.copy(state=VoiceAssistantState.EXECUTING,statusDetail="Executing: \"$finalText\"",lastRecognizedText=finalText,livePartialText="",bufferedContextPrefix="",isStreamingActive=false,isAwaitingNextWord=false)
  val result:CommandExecutionResult=commandEngine.executeResolvedCommand(finalText,resolution.parsedCommand,timeMs)
  if(result.success)setSuccessState(finalText,result.parsedCommand?.jsonPayload ?: "{}",result.message)else setErrorState(result.message,finalText,result.parsedCommand?.jsonPayload ?: "{}")
 }
 private fun scheduleContextExpiration(){contextExpiryJob?.cancel();contextExpiryJob=scope.launch{delay(ContextualTranscriptAccumulator.DEFAULT_CONTEXT_WINDOW_MS);if(accumulator.getActivePendingPrefix()==null&&_uiSnapshot.value.state==VoiceAssistantState.IDLE)_uiSnapshot.value=_uiSnapshot.value.copy(bufferedContextPrefix="",isAwaitingNextWord=false,statusDetail="Tap mic to speak an English command")}}
 private fun setSuccessState(text:String,json:String,message:String){_uiSnapshot.value=VoiceUiSnapshot(state=VoiceAssistantState.SUCCESS,statusDetail=message,lastRecognizedText=text,lastCommandJson=json,lastExecutionMessage=message,lastSuccess=true);scheduleReturnToIdle()}
 private fun setErrorState(message:String,text:String=_uiSnapshot.value.lastRecognizedText,json:String=_uiSnapshot.value.lastCommandJson){_uiSnapshot.value=VoiceUiSnapshot(state=VoiceAssistantState.ERROR,statusDetail=message,lastRecognizedText=text,lastCommandJson=json,lastExecutionMessage=message,lastSuccess=false,bufferedContextPrefix=accumulator.getActivePendingPrefix().orEmpty(),isAwaitingNextWord=accumulator.getActivePendingPrefix()!=null);scheduleReturnToIdle()}
 private fun scheduleReturnToIdle(){resetJob?.cancel();resetJob=scope.launch{delay(2400);val held=accumulator.getActivePendingPrefix().orEmpty();_uiSnapshot.value=_uiSnapshot.value.copy(state=VoiceAssistantState.IDLE,statusDetail=if(held.isNotBlank())"Held \"$held\" — tap mic & say target word" else "Tap mic to speak an English command",bufferedContextPrefix=held,isAwaitingNextWord=held.isNotBlank())}}
}