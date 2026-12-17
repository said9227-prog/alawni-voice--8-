package com.example.speech
import kotlinx.serialization.Serializable

enum class ModelVariant(val modelId:String,val displayName:String,val folderName:String,val archCode:Int,val estimatedSizeBytes:Long,val supportsKeyterms:Boolean) {
    PARAKEET("parakeet-tdt-ctc-110m-en-int8","Parakeet TDT-CTC 110M INT8 (English)","parakeet-tdt-ctc-110m-en-int8",0,136_510_421L,false);
    companion object { fun fromNameOrDefault(name:String?):ModelVariant=PARAKEET }
}
enum class ModelInstallStatus { NOT_INSTALLED,DOWNLOADING,VERIFYING,READY_UNLOADED,LOADING,READY_LOADED,ERROR }
@Serializable data class ModelFileEntry(val name:String,val sizeBytes:Long,val sha256:String,val required:Boolean=true)
@Serializable data class ModelManifest(
 val modelName:String="Parakeet TDT-CTC 110M INT8 (English)",val modelId:String="parakeet-tdt-ctc-110m-en-int8",
 val version:String="sherpa-onnx-1.13.8-int8",val architecture:String="nemo_transducer",val archCode:Int=0,
 val supportsKeyterms:Boolean=false,val runtimePackage:String="com.k2fsa:sherpa-onnx:1.13.8",
 val license:String="CC BY 4.0",val files:List<ModelFileEntry> = emptyList(),val installedAtEpochMs:Long=0L
)
data class ModelIntegrityReport(val isValid:Boolean,val runtimeCompatible:Boolean,val totalSizeBytes:Long,val checkedFiles:List<String>,val missingFiles:List<String>,val corruptFiles:List<String>,val summary:String,val variant:ModelVariant=ModelVariant.PARAKEET)
data class ModelDownloadState(val isDownloading:Boolean=false,val isCancelled:Boolean=false,val currentFile:String="",val completedFiles:Int=0,val totalFiles:Int=4,val bytesDownloaded:Long=0L,val totalBytes:Long=136_510_421L,val progressFraction:Float=0f,val statusText:String="Not started",val errorMessage:String?=null)
data class ResolvedRemoteFile(val name:String,val urls:List<String>,val expectedSizeBytes:Long=0L,val knownSha256:String?=null)
