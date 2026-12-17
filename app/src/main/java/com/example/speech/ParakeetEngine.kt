package com.example.speech
import android.os.SystemClock
import com.example.performance.PerformanceTracker
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

data class TranscriptionResult(val text:String,val confidence:Float,val recognitionTimeMs:Long,val audioProcessingTimeMs:Long)
class ParakeetEngine(private val storageManager:ModelStorageManager,private val performanceTracker:PerformanceTracker){
 companion object {
  fun sanitizeKeyterms(terms:List<String>):List<String> {
   val seen=mutableSetOf<String>()
   return terms.map { it.replace(","," ").replace(Regex("\\s+")," ").trim() }
    .filter { it.isNotBlank() && seen.add(it.lowercase()) }.take(100)
  }
 }
 private val mutex=Mutex();private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
 private var recognizer:OfflineRecognizer?=null;private var unloadJob:Job?=null
 private var cpuThreads=2;private var autoUnloadSeconds=90;private var terms:List<String> = emptyList();private var termsEnabled=true;private var hotwordBoost=1.5f
 private val _modelStatus=MutableStateFlow(if(storageManager.hasAllRequiredFiles())ModelInstallStatus.READY_UNLOADED else ModelInstallStatus.NOT_INSTALLED)
 val modelStatus:StateFlow<ModelInstallStatus> = _modelStatus.asStateFlow()
 private val _lastError=MutableStateFlow<String?>(null);val lastError:StateFlow<String?> = _lastError.asStateFlow()
 private val _activeVariant=MutableStateFlow<ModelVariant?>(if(storageManager.hasAllRequiredFiles())ModelVariant.PARAKEET else null);val activeVariant:StateFlow<ModelVariant?> = _activeVariant.asStateFlow()
 private val _keytermsActiveOnEngine=MutableStateFlow(false);val keytermsActiveOnEngine:StateFlow<Boolean> = _keytermsActiveOnEngine.asStateFlow()
 private val _activeKeytermsCount=MutableStateFlow(0);val activeKeytermsCount:StateFlow<Int> = _activeKeytermsCount.asStateFlow()
 fun updateRuntimeConfig(cpuThreads:Int,autoUnloadSeconds:Int,preferredModelVariant:ModelVariant=ModelVariant.PARAKEET){this.cpuThreads=cpuThreads.coerceIn(1,2);this.autoUnloadSeconds=autoUnloadSeconds.coerceIn(30,600);refreshInstallState()}
 fun updateKeytermsConfig(terms:List<String>,enabled:Boolean,boostStrength:Float){
  val clean=sanitizeKeyterms(terms)
  if(clean==this.terms&&enabled==termsEnabled)return
  this.terms=clean;termsEnabled=enabled;this.hotwordBoost=boostStrength.coerceIn(0.5f,5f);_activeKeytermsCount.value=if(enabled)clean.size else 0
  scope.launch{mutex.withLock{runCatching{recognizer?.release()};recognizer=null;_keytermsActiveOnEngine.value=false;if(storageManager.hasAllRequiredFiles())_modelStatus.value=ModelInstallStatus.READY_UNLOADED}}
 }
 fun refreshInstallState(){if(_modelStatus.value in listOf(ModelInstallStatus.LOADING,ModelInstallStatus.DOWNLOADING,ModelInstallStatus.VERIFYING))return;val installed=storageManager.hasAllRequiredFiles(ModelVariant.PARAKEET);_activeVariant.value=if(installed)ModelVariant.PARAKEET else null;_modelStatus.value=when{recognizer!=null->ModelInstallStatus.READY_LOADED;installed->ModelInstallStatus.READY_UNLOADED;else->ModelInstallStatus.NOT_INSTALLED}}
 suspend fun ensureLoaded():Result<Unit> = mutex.withLock{withContext(Dispatchers.IO){
  if(recognizer!=null){_modelStatus.value=ModelInstallStatus.READY_LOADED;scheduleAutoUnload();return@withContext Result.success(Unit)}
  _modelStatus.value=ModelInstallStatus.LOADING;_lastError.value=null;val started=SystemClock.elapsedRealtime()
  try{
   val report=storageManager.verifyInternalModel(ModelVariant.PARAKEET);if(!report.isValid)throw IllegalStateException(report.summary)
   val dir=storageManager.getInternalModelDir(ModelVariant.PARAKEET)
   val hot=File(dir,"hotwords.txt")
   val hotPath=if(termsEnabled&&terms.isNotEmpty()){hot.writeText(terms.joinToString("\n"));hot.absolutePath}else{hot.delete();""}
   val mc=OfflineModelConfig(transducer=OfflineTransducerModelConfig(encoder=File(dir,"encoder.int8.onnx").absolutePath,decoder=File(dir,"decoder.int8.onnx").absolutePath,joiner=File(dir,"joiner.int8.onnx").absolutePath),tokens=File(dir,"tokens.txt").absolutePath,numThreads=cpuThreads,provider="cpu",modelType="nemo_transducer")
   val cfg=OfflineRecognizerConfig(featConfig=FeatureConfig(sampleRate=16000,featureDim=80),modelConfig=mc,decodingMethod="greedy_search",hotwordsFile=hotPath,hotwordsScore=hotwordBoost)
   recognizer=OfflineRecognizer(config=cfg)
   performanceTracker.recordModelLoadTime((SystemClock.elapsedRealtime()-started).coerceAtLeast(1L))
   _keytermsActiveOnEngine.value=hotPath.isNotBlank();_modelStatus.value=ModelInstallStatus.READY_LOADED;scheduleAutoUnload();Result.success(Unit)
  }catch(t:Throwable){runCatching{recognizer?.release()};recognizer=null;_modelStatus.value=ModelInstallStatus.ERROR;val msg="Parakeet load failed: ${t.message ?: t.javaClass.simpleName}";_lastError.value=msg;Result.failure(IllegalStateException(msg,t))}
 }}
 suspend fun transcribeOffline(samples:FloatArray):Result<TranscriptionResult>{
  if(samples.size<4000)return Result.failure(IllegalArgumentException("Recording too short"))
  val load=ensureLoaded();if(load.isFailure)return Result.failure(load.exceptionOrNull()!!)
  return try{withContext(Dispatchers.Default){mutex.withLock{
   val active=recognizer?:throw IllegalStateException("Parakeet recognizer unavailable")
   unloadJob?.cancel();val start=SystemClock.elapsedRealtime();val stream=active.createStream()
   try{stream.acceptWaveform(samples,16000);active.decode(stream);val text=active.getResult(stream).text.trim();val elapsed=(SystemClock.elapsedRealtime()-start).coerceAtLeast(1L);scheduleAutoUnload();Result.success(TranscriptionResult(text,0.92f,elapsed,elapsed))}
   finally{stream.release()}
  }}}catch(t:Throwable){_lastError.value=t.message;Result.failure(t)}
 }
 suspend fun unloadModel()=mutex.withLock{withContext(Dispatchers.IO){unloadJob?.cancel();runCatching{recognizer?.release()};recognizer=null;_keytermsActiveOnEngine.value=false;_modelStatus.value=if(storageManager.hasAllRequiredFiles())ModelInstallStatus.READY_UNLOADED else ModelInstallStatus.NOT_INSTALLED}}
 private fun scheduleAutoUnload(){unloadJob?.cancel();unloadJob=scope.launch{delay(autoUnloadSeconds*1000L);unloadModel()}}
}