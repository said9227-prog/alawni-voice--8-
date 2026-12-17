package com.example.speech
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class ModelDownloadManager(private val storageManager:ModelStorageManager,private val client:OkHttpClient=OkHttpClient.Builder().connectTimeout(30,TimeUnit.SECONDS).readTimeout(90,TimeUnit.SECONDS).followRedirects(true).build()){
 private val _downloadState=MutableStateFlow(ModelDownloadState()); val downloadState:StateFlow<ModelDownloadState> = _downloadState.asStateFlow()
 @Volatile private var activeJob:Job?=null
 fun resolveParakeetFiles(variant:ModelVariant=ModelVariant.PARAKEET):List<ResolvedRemoteFile>{
  val base="https://huggingface.co/krut42/voice-parakeet-tdt-110m-en-int8/resolve/main"
  return listOf(
   ResolvedRemoteFile("encoder.int8.onnx",listOf("$base/encoder.int8.onnx"),131113202L,"0f35509ddeb9b39002fb077d979a9fe74f06eb0bc4dd5c34f512f82e5111d657"),
   ResolvedRemoteFile("decoder.int8.onnx",listOf("$base/decoder.int8.onnx"),3955863L,"f7c331c5504c2e593c76ed22b728e3f554af6c4a383dde862e719ced08b1da19"),
   ResolvedRemoteFile("joiner.int8.onnx",listOf("$base/joiner.int8.onnx"),1411403L,"bf7dff69e9f2cdbe9943d70da358f38b361c115ba0105bae7e908e0d6ec782f6"),
   ResolvedRemoteFile("tokens.txt",listOf("$base/tokens.txt"),9953L,"450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10"))
 }
 suspend fun fetchTotalRemoteSizeBytes(variant:ModelVariant=ModelVariant.PARAKEET)=resolveParakeetFiles(variant).sumOf{it.expectedSizeBytes}
 suspend fun downloadModel(customTreeUri:String?,variant:ModelVariant=ModelVariant.PARAKEET):Result<ModelIntegrityReport> = coroutineScope{
  activeJob=coroutineContext[Job]; val dir=storageManager.getStagingDir(variant).apply{mkdirs()}; val files=resolveParakeetFiles(variant); val total=files.sumOf{it.expectedSizeBytes}
  _downloadState.value=ModelDownloadState(isDownloading=true,totalFiles=files.size,totalBytes=total,statusText="Downloading Parakeet English model…")
  try{
   withContext(Dispatchers.IO){var base=0L; files.forEachIndexed{idx,f->if(!isActive)throw CancellationException("Cancelled");val part=File(dir,"${f.name}.part");val dst=File(dir,f.name)
    if(dst.exists()&&hash(dst)==f.knownSha256){base+=dst.length()}else{downloadOne(f,part,dst,idx,files.size,base,total);base+=dst.length()}
   }}
   _downloadState.value=_downloadState.value.copy(statusText="Verifying SHA-256…")
   val result=storageManager.finalizeFromStaging(dir,customTreeUri,files.associate{it.name to it.knownSha256.orEmpty()},variant)
   result.fold({report->_downloadState.value=ModelDownloadState(completedFiles=files.size,totalFiles=files.size,bytesDownloaded=report.totalSizeBytes,totalBytes=report.totalSizeBytes,progressFraction=1f,statusText="Parakeet installed and verified")},{e->_downloadState.value=_downloadState.value.copy(isDownloading=false,statusText="Verification failed",errorMessage=e.message)})
   result
  }catch(c:CancellationException){_downloadState.value=_downloadState.value.copy(isDownloading=false,isCancelled=true,statusText="Paused; partial downloads retained");Result.failure(c)}
  catch(t:Throwable){_downloadState.value=_downloadState.value.copy(isDownloading=false,statusText="Download failed",errorMessage=t.message);Result.failure(t)}
  finally{activeJob=null}
 }
 private suspend fun downloadOne(f:ResolvedRemoteFile,part:File,dst:File,index:Int,count:Int,base:Long,total:Long){
  val job = currentCoroutineContext()[Job] ?: error("Download coroutine job missing")
  var last:Throwable?=null
  repeat(3){attempt->try{
   val offset=if(part.exists())part.length() else 0L;val b=Request.Builder().url(f.urls.first());if(offset>0)b.header("Range","bytes=$offset-")
   client.newCall(b.build()).execute().use{r->
    if(r.code==416){part.delete();throw IOException("Range reset for ${f.name}")};if(!r.isSuccessful&&r.code!=206)throw IOException("HTTP ${r.code}")
    val append=r.code==206&&offset>0;if(!append&&offset>0)part.delete();val body=r.body?:throw IOException("Empty response")
    body.byteStream().use{input->FileOutputStream(part,append).use{out->val buf=ByteArray(65536);var countBytes=if(append)offset else 0L
     while(job.isActive){val n=input.read(buf);if(n<0)break;out.write(buf,0,n);countBytes+=n;val done=base+countBytes;_downloadState.value=ModelDownloadState(isDownloading=true,currentFile=f.name,completedFiles=index,totalFiles=count,bytesDownloaded=done,totalBytes=total,progressFraction=(done.toFloat()/total).coerceIn(0f,1f),statusText="Downloading ${f.name}")}
     out.fd.sync()
    }}
   }
   if(part.length()!=f.expectedSizeBytes||hash(part)!=f.knownSha256)throw IOException("Size/SHA-256 verification failed for ${f.name}")
   if(dst.exists())dst.delete();if(!part.renameTo(dst)){part.copyTo(dst,true);part.delete()};return
  }catch(t:Throwable){last=t;if(attempt<2)delay(900L*(attempt+1))}}
  throw IOException("Failed ${f.name}: ${last?.message}",last)
 }
 private fun hash(f:File):String{val d=MessageDigest.getInstance("SHA-256");f.inputStream().use{i->val b=ByteArray(65536);while(true){val n=i.read(b);if(n<0)break;d.update(b,0,n)}};return d.digest().joinToString(""){"%02x".format(it)}}
 fun cancelDownload(){activeJob?.cancel();_downloadState.value=_downloadState.value.copy(isDownloading=false,isCancelled=true,statusText="Cancelled; resumable files kept")}
}