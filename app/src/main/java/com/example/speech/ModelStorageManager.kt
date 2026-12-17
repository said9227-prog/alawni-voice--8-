package com.example.speech

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

class ModelStorageManager(private val context: Context) {

    companion object {
        const val PUBLIC_RELATIVE_BASE = "Download/ALAWNI VOICE/Models"
        const val PUBLIC_RELATIVE_PATH = "$PUBLIC_RELATIVE_BASE/moonshine-tiny"
        const val MODEL_FOLDER_NAME = "moonshine-tiny"
        const val ESTIMATED_MODEL_SIZE_BYTES = 43_943_830L

        val REQUIRED_MODEL_FILES = listOf(
            "encoder_model.ort",
            "decoder_model_merged.ort",
            "tokenizer.bin"
        )

        val STREAMING_REQUIRED_FILES = listOf(
            "encoder.ort",
            "decoder_kv.ort",
            "cross_kv.ort",
            "frontend.model.ort",
            "frontend.weights.ort",
            "adapter.ort",
            "tokenizer.bin",
            "streaming_config.json"
        )

        val OPTIONAL_MODEL_FILES = listOf(
            "decoder_with_attention.ort",
            "decoder_kv_with_attention.ort",
            "config.json",
            "manifest.json"
        )

        private val MIN_FILE_SIZES = mapOf(
            "encoder_model.ort" to 500_000L,
            "decoder_model_merged.ort" to 500_000L,
            "encoder.ort" to 500_000L,
            "decoder_kv.ort" to 500_000L,
            "cross_kv.ort" to 100_000L,
            "frontend.model.ort" to 4_000L,
            "frontend.weights.ort" to 100_000L,
            "adapter.ort" to 100_000L,
            "tokenizer.bin" to 10_000L,
            "streaming_config.json" to 50L
        )

        // Exact sizes from Moonshine Voice v0.1.6's generated model catalog
        // for tiny-streaming-en/quantized_26_11_02. Header-only ORTM checks
        // are insufficient: a different ONNX model can also have an ORTM header.
        private val STREAMING_EXPECTED_FILE_SIZES = mapOf(
            "encoder.ort" to 7_675_392L,
            "decoder_kv.ort" to 32_748_720L,
            "cross_kv.ort" to 1_287_504L,
            "frontend.model.ort" to 23_392L,
            "frontend.weights.ort" to 2_093_416L,
            "adapter.ort" to 1_319_616L,
            "tokenizer.bin" to 249_974L,
            "streaming_config.json" to 509L
        )
    }

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun requiredFilesFor(variant: ModelVariant): List<String> = when (variant) {
        ModelVariant.TINY_STREAMING -> STREAMING_REQUIRED_FILES
        ModelVariant.TINY_STANDARD -> REQUIRED_MODEL_FILES
    }

    fun allAllowedFilenames(): Set<String> =
        (REQUIRED_MODEL_FILES + STREAMING_REQUIRED_FILES + OPTIONAL_MODEL_FILES).toSet()

    fun getInternalModelDir(variant: ModelVariant = ModelVariant.TINY_STANDARD): File =
        File(context.filesDir, "models/${variant.folderName}").apply { mkdirs() }

    fun getPublicDownloadsModelDir(variant: ModelVariant = ModelVariant.TINY_STANDARD): File {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(downloads, "ALAWNI VOICE/Models/${variant.folderName}")
    }

    fun getStagingDir(variant: ModelVariant = ModelVariant.TINY_STANDARD): File =
        File(context.cacheDir, "model_staging/${variant.folderName}").apply { mkdirs() }

    fun getDisplayStorageLocation(
        customTreeUri: String?,
        variant: ModelVariant = ModelVariant.TINY_STANDARD
    ): String {
        val publicDir = getPublicDownloadsModelDir(variant)
        return when {
            !customTreeUri.isNullOrBlank() ->
                "Custom SAF Folder + $PUBLIC_RELATIVE_BASE/${variant.folderName}"
            areAllRequiredReadableIn(publicDir, variant) ->
                publicDir.absolutePath
            else ->
                "Internal Storage/$PUBLIC_RELATIVE_BASE/${variant.folderName}"
        }
    }

    fun detectInstalledVariants(): List<ModelVariant> {
        return ModelVariant.entries.filter { hasAllRequiredFiles(it) }
    }

    fun resolveBestInstalledVariant(preferred: ModelVariant): ModelVariant? {
        if (hasAllRequiredFiles(preferred)) return preferred
        return ModelVariant.entries.firstOrNull { hasAllRequiredFiles(it) }
    }

    fun resolveActiveModelDirectory(variant: ModelVariant = ModelVariant.TINY_STANDARD): File {
        val publicDir = getPublicDownloadsModelDir(variant)
        if (areAllRequiredReadableIn(publicDir, variant)) {
            return publicDir
        }
        discoverReadableDownloadDir(variant)?.let { discovered ->
            val internalDir = getInternalModelDir(variant)
            if (discovered.absolutePath != internalDir.absolutePath) {
                copyModelFiles(discovered, internalDir, variant)
                return discovered
            }
        }
        return getInternalModelDir(variant)
    }

    fun getCandidateDirectoriesForInference(variant: ModelVariant): List<File> {
        return listOfNotNull(
            getPublicDownloadsModelDir(variant),
            discoverReadableDownloadDir(variant),
            getInternalModelDir(variant)
        ).distinctBy { it.absolutePath }
    }

    fun hasAllRequiredFiles(variant: ModelVariant? = null): Boolean {
        if (variant == null) {
            return ModelVariant.entries.any { hasAllRequiredFiles(it) }
        }
        if (areAllRequiredReadableIn(getPublicDownloadsModelDir(variant), variant)) return true
        if (areAllRequiredReadableIn(getInternalModelDir(variant), variant)) return true
        if (discoverReadableDownloadDir(variant) != null) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mediaUris = queryMediaStoreDownloadsForModelFiles(variant)
            if (requiredFilesFor(variant).all { it in mediaUris.keys }) return true
        }
        return false
    }

    fun readManifest(variant: ModelVariant = ModelVariant.TINY_STANDARD): ModelManifest? {
        val publicManifest = File(getPublicDownloadsModelDir(variant), "manifest.json")
        val internalManifest = File(getInternalModelDir(variant), "manifest.json")
        val manifestFile = when {
            publicManifest.exists() && publicManifest.canRead() -> publicManifest
            internalManifest.exists() -> internalManifest
            else -> return null
        }
        return runCatching { json.decodeFromString<ModelManifest>(manifestFile.readText()) }.getOrNull()
    }

    suspend fun scanAndImportFromDownloads(
        customTreeUri: String?,
        preferredVariant: ModelVariant = ModelVariant.TINY_STREAMING
    ): Result<ModelIntegrityReport> = withContext(Dispatchers.IO) {
        try {
            val variantsToCheck = listOf(preferredVariant) +
                ModelVariant.entries.filter { it != preferredVariant }

            for (variant in variantsToCheck) {
                val candidateDir = discoverReadableDownloadDir(variant)
                if (candidateDir != null && verifyDirectory(candidateDir, variant = variant).isValid) {
                    val staging = getStagingDir(variant).apply { deleteRecursively(); mkdirs() }
                    copyModelFiles(candidateDir, staging, variant)
                    return@withContext finalizeFromStaging(staging, customTreeUri, variant = variant)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                for (variant in variantsToCheck) {
                    val foundUris = queryMediaStoreDownloadsForModelFiles(variant)
                    val req = requiredFilesFor(variant)
                    if (req.all { it in foundUris.keys }) {
                        val staging = getStagingDir(variant).apply { deleteRecursively(); mkdirs() }
                        for ((name, uri) in foundUris) {
                            val dst = File(staging, name)
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dst.outputStream().use { out -> input.copyTo(out) }
                            }
                        }
                        return@withContext finalizeFromStaging(staging, customTreeUri, variant = variant)
                    }
                }
            }

            Result.failure(
                IllegalStateException(
                    "No readable Moonshine model files found directly in Download. " +
                        "On Android 11+, browser-downloaded files require tapping 'From Folder' or 'Import Files' to grant access."
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun finalizeFromStaging(
        stagingDir: File,
        customTreeUri: String?,
        knownChecksums: Map<String, String> = emptyMap(),
        variant: ModelVariant = detectVariantInDir(stagingDir) ?: ModelVariant.TINY_STANDARD
    ): Result<ModelIntegrityReport> = withContext(Dispatchers.IO) {
        val internalDir = getInternalModelDir(variant)
        val required = requiredFilesFor(variant)
        try {
            val missing = required.filter { !File(stagingDir, it).exists() }
            if (missing.isNotEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Incomplete ${variant.displayName} package. Missing: ${missing.joinToString()}")
                )
            }

            val preCheck = verifyDirectory(stagingDir, knownChecksums, variant)
            if (!preCheck.isValid) {
                return@withContext Result.failure(IllegalStateException(preCheck.summary))
            }

            internalDir.mkdirs()
            (required + OPTIONAL_MODEL_FILES).forEach { name ->
                File(internalDir, name).takeIf { it.exists() }?.delete()
            }
            copyModelFiles(stagingDir, internalDir, variant)
            writeDefaultConfigIfMissing(internalDir, variant)

            val entries = (required + OPTIONAL_MODEL_FILES)
                .distinct()
                .filter { it != "manifest.json" && it != "config.json" }
                .mapNotNull { fileName ->
                    val f = File(internalDir, fileName)
                    if (!f.exists()) null
                    else ModelFileEntry(
                        name = fileName,
                        sizeBytes = f.length(),
                        sha256 = sha256OfFile(f),
                        required = fileName in required
                    )
                }

            val manifest = ModelManifest(
                modelName = variant.displayName,
                modelId = variant.modelId,
                version = if (variant == ModelVariant.TINY_STREAMING) "26.11.02-streaming-ort" else "1.0.0-ort",
                architecture = if (variant == ModelVariant.TINY_STREAMING) {
                    "MOONSHINE_MODEL_ARCH_TINY_STREAMING"
                } else {
                    "MOONSHINE_MODEL_ARCH_TINY"
                },
                archCode = variant.archCode,
                supportsKeyterms = variant.supportsKeyterms,
                files = entries,
                installedAtEpochMs = System.currentTimeMillis()
            )
            File(internalDir, "manifest.json").writeText(json.encodeToString(manifest))

            mirrorToUserVisibleStorage(internalDir, customTreeUri, variant)
            stagingDir.deleteRecursively()
            Result.success(verifyInternalModel(variant))
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun importFromDocumentUris(
        uris: List<Uri>,
        customTreeUri: String?
    ): Result<ModelIntegrityReport> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext Result.failure(IllegalArgumentException("No files selected."))
        val staging = File(context.cacheDir, "model_staging/import_tmp").apply {
            deleteRecursively()
            mkdirs()
        }
        val allowedNames = allAllowedFilenames()
        try {
            uris.forEach { uri ->
                val fileName = resolveDisplayName(uri)
                    ?: return@withContext Result.failure(IllegalArgumentException("Unable to read filename for $uri"))
                val safeName = fileName.substringAfterLast('/')
                if (safeName in allowedNames) {
                    val outFile = File(staging, safeName)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    } ?: return@withContext Result.failure(IllegalStateException("Cannot open $safeName"))
                }
            }
            val detected = detectVariantInDir(staging) ?: ModelVariant.TINY_STANDARD
            finalizeFromStaging(staging, customTreeUri, variant = detected)
        } catch (t: Throwable) {
            staging.deleteRecursively()
            Result.failure(t)
        }
    }

    suspend fun importFromTreeUri(
        treeUri: Uri,
        customTreeUri: String?
    ): Result<ModelIntegrityReport> = withContext(Dispatchers.IO) {
        val staging = File(context.cacheDir, "model_staging/import_tree_tmp").apply {
            deleteRecursively()
            mkdirs()
        }
        val allowedNames = allAllowedFilenames()
        try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val childId = cursor.getString(idIdx)
                    val displayName = cursor.getString(nameIdx) ?: continue
                    if (displayName in allowedNames) {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val outFile = File(staging, displayName)
                        context.contentResolver.openInputStream(fileUri)?.use { input ->
                            outFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            }
            val detected = detectVariantInDir(staging) ?: ModelVariant.TINY_STANDARD
            finalizeFromStaging(staging, customTreeUri, variant = detected)
        } catch (t: Throwable) {
            staging.deleteRecursively()
            Result.failure(t)
        }
    }

    suspend fun verifyInternalModel(variant: ModelVariant = ModelVariant.TINY_STANDARD): ModelIntegrityReport =
        withContext(Dispatchers.IO) {
            var dir = resolveActiveModelDirectory(variant)
            val internalDir = getInternalModelDir(variant)
            if (!areAllRequiredReadableIn(dir, variant) && !areAllRequiredReadableIn(internalDir, variant)) {
                syncMediaStoreToInternalIfPossible(variant)
                dir = resolveActiveModelDirectory(variant)
            }
            if (dir.absolutePath != internalDir.absolutePath && areAllRequiredReadableIn(dir, variant)) {
                copyModelFiles(dir, internalDir, variant)
            }
            val manifest = readManifest(variant)
            val expectedChecksums = manifest?.files?.associate { it.name to it.sha256 } ?: emptyMap()
            verifyDirectory(dir, expectedChecksums, variant)
        }

    fun verifyDirectory(
        dir: File,
        expectedChecksums: Map<String, String> = emptyMap(),
        variant: ModelVariant = ModelVariant.TINY_STANDARD
    ): ModelIntegrityReport {
        val checked = mutableListOf<String>()
        val missing = mutableListOf<String>()
        val corrupt = mutableListOf<String>()
        var totalSize = 0L

        for (fileName in requiredFilesFor(variant)) {
            val file = File(dir, fileName)
            if (!file.exists()) {
                missing.add(fileName)
                continue
            }
            checked.add(fileName)
            val len = file.length()
            totalSize += len
            val minLen = MIN_FILE_SIZES[fileName] ?: 1L
            if (len < minLen) {
                corrupt.add("$fileName (size $len bytes < minimum $minLen bytes)")
                continue
            }
            val expectedExactSize = if (variant == ModelVariant.TINY_STREAMING) {
                STREAMING_EXPECTED_FILE_SIZES[fileName]
            } else null
            if (expectedExactSize != null && len != expectedExactSize) {
                corrupt.add("$fileName (wrong model/version: $len bytes; expected $expectedExactSize bytes for Moonshine Tiny Streaming 26.11.02)")
                continue
            }
            if (!isValidModelFile(file, fileName)) {
                val hint = if (fileName.endsWith(".ort")) {
                    "invalid ORT binary (${describeFileHeader(file)}); expected ORTM header"
                } else {
                    "invalid format (${describeFileHeader(file)})"
                }
                corrupt.add("$fileName ($hint)")
                continue
            }
            val expectedHash = expectedChecksums[fileName]
            if (!expectedHash.isNullOrBlank()) {
                val actualHash = sha256OfFile(file)
                if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                    corrupt.add("$fileName (SHA-256 mismatch)")
                }
            }
        }

        val manifest = File(dir, "manifest.json")
        if (manifest.exists()) {
            checked.add("manifest.json")
            totalSize += manifest.length()
        }

        val isValid = missing.isEmpty() && corrupt.isEmpty()
        val summary = when {
            missing.isNotEmpty() -> "Missing required files for ${variant.displayName}: ${missing.joinToString()}"
            corrupt.isNotEmpty() -> "Corrupt or incompatible files: ${corrupt.joinToString()}"
            else -> "Verified ${checked.size} files (${String.format("%.1f", totalSize / (1024.0 * 1024.0))} MB) at ${dir.absolutePath}. Compatible with ${variant.displayName}."
        }
        return ModelIntegrityReport(
            isValid = isValid,
            runtimeCompatible = isValid,
            totalSizeBytes = totalSize,
            checkedFiles = checked,
            missingFiles = missing,
            corruptFiles = corrupt,
            summary = summary,
            variant = variant
        )
    }

    suspend fun deleteModel(variant: ModelVariant? = null): Boolean = withContext(Dispatchers.IO) {
        val targets = if (variant == null) ModelVariant.entries else listOf(variant)
        var anyDeleted = false
        for (v in targets) {
            if (getInternalModelDir(v).deleteRecursively()) anyDeleted = true
            getInternalModelDir(v).mkdirs()
            runCatching { getPublicDownloadsModelDir(v).deleteRecursively() }
            deleteMediaStoreCopies(v)
        }
        anyDeleted
    }

    fun sha256OfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun detectVariantInDir(dir: File): ModelVariant? {
        val hasStreaming = STREAMING_REQUIRED_FILES.count { File(dir, it).exists() }
        val hasStandard = REQUIRED_MODEL_FILES.count { File(dir, it).exists() }
        return when {
            hasStreaming >= 6 || File(dir, "streaming_config.json").exists() || File(dir, "encoder.ort").exists() ->
                ModelVariant.TINY_STREAMING
            hasStandard > 0 -> ModelVariant.TINY_STANDARD
            else -> null
        }
    }

    private fun areAllRequiredReadableIn(dir: File, variant: ModelVariant): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        return requiredFilesFor(variant).all { name ->
            val file = File(dir, name)
            file.exists() && file.canRead() && isValidModelFile(file, name)
        }
    }

    private fun discoverReadableDownloadDir(variant: ModelVariant): File? {
        val downloadsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val candidates = listOf(
            File(downloadsRoot, "ALAWNI VOICE/Models/${variant.folderName}"),
            File(downloadsRoot, variant.folderName),
            downloadsRoot
        )
        return candidates.firstOrNull { areAllRequiredReadableIn(it, variant) }
    }

    fun queryMediaStoreDownloadsForModelFiles(
        variant: ModelVariant = ModelVariant.TINY_STANDARD
    ): Map<String, Uri> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyMap()
        val result = mutableMapOf<String, Uri>()
        val targetNames = (requiredFilesFor(variant) + OPTIONAL_MODEL_FILES).toSet()
        val projection = arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.Downloads.DISPLAY_NAME
        )
        try {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Downloads.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx) ?: continue
                    if (name in targetNames && name !in result) {
                        val id = cursor.getLong(idIdx)
                        result[name] = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return result
    }

    fun readRequiredBytesFromMediaStore(): Triple<ByteArray, ByteArray, ByteArray>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val uris = queryMediaStoreDownloadsForModelFiles(ModelVariant.TINY_STANDARD)
        if (!REQUIRED_MODEL_FILES.all { it in uris.keys }) return null
        return try {
            val enc = context.contentResolver.openInputStream(uris.getValue("encoder_model.ort"))?.use { it.readBytes() }
                ?: return null
            val dec = context.contentResolver.openInputStream(uris.getValue("decoder_model_merged.ort"))?.use { it.readBytes() }
                ?: return null
            val tok = context.contentResolver.openInputStream(uris.getValue("tokenizer.bin"))?.use { it.readBytes() }
                ?: return null
            if (!hasOrtMagic(enc) || !hasOrtMagic(dec) || tok.size < 10_000) return null
            Triple(enc, dec, tok)
        } catch (_: Throwable) {
            null
        }
    }

    fun syncMediaStoreToInternalIfPossible(variant: ModelVariant): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val uris = queryMediaStoreDownloadsForModelFiles(variant)
        if (!requiredFilesFor(variant).all { it in uris.keys }) return false
        val internalDir = getInternalModelDir(variant).apply { mkdirs() }
        return try {
            for ((name, uri) in uris) {
                val dst = File(internalDir, name)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dst.outputStream().use { out -> input.copyTo(out) }
                }
            }
            areAllRequiredReadableIn(internalDir, variant)
        } catch (_: Throwable) {
            false
        }
    }

    fun inspectDirectoryDiagnostics(dir: File, variant: ModelVariant = ModelVariant.TINY_STANDARD): String {
        if (!dir.exists()) return "${dir.absolutePath}: [directory does not exist]"
        val details = requiredFilesFor(variant).map { name ->
            val f = File(dir, name)
            if (!f.exists()) "$name=MISSING"
            else "$name=${f.length()}B(${describeFileHeader(f)},r=${f.canRead()})"
        }
        return "${dir.absolutePath}: ${details.joinToString(", ")}"
    }

    private fun copyModelFiles(sourceDir: File, destDir: File, variant: ModelVariant) {
        destDir.mkdirs()
        val allowed = (requiredFilesFor(variant) + OPTIONAL_MODEL_FILES).toSet()
        sourceDir.listFiles()?.forEach { src ->
            if (src.isFile && src.name in allowed && src.canRead()) {
                val dst = File(destDir, src.name)
                if (src.absolutePath != dst.absolutePath) {
                    src.copyTo(dst, overwrite = true)
                }
            }
        }
    }

    fun isValidModelFile(file: File, expectedName: String = file.name): Boolean {
        if (!file.exists() || !file.isFile || !file.canRead()) return false
        val minLen = MIN_FILE_SIZES[expectedName] ?: 1L
        if (file.length() < minLen) return false
        val expectedStreamingSize = STREAMING_EXPECTED_FILE_SIZES[expectedName]
        if (expectedStreamingSize != null && file.length() != expectedStreamingSize) return false
        return try {
            FileInputStream(file).use { input ->
                val header = ByteArray(16)
                val read = input.read(header)
                if (read < 8) return false
                val textPrefix = String(header, 0, minOf(read, 12), Charsets.UTF_8).trimStart()
                when {
                    expectedName.endsWith(".json") -> textPrefix.startsWith("{")
                    expectedName.endsWith(".ort") -> {
                        if (textPrefix.startsWith("<") || textPrefix.startsWith("{") || textPrefix.startsWith("PK")) {
                            false
                        } else {
                            hasOrtMagic(header, read)
                        }
                    }
                    else -> !(textPrefix.startsWith("<") || textPrefix.startsWith("{") || textPrefix.startsWith("PK"))
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun hasOrtMagic(bytes: ByteArray, length: Int = bytes.size): Boolean {
        if (length < 8) return false
        return bytes[4] == 'O'.code.toByte() &&
            bytes[5] == 'R'.code.toByte() &&
            bytes[6] == 'T'.code.toByte() &&
            bytes[7] == 'M'.code.toByte()
    }

    private fun describeFileHeader(file: File): String {
        if (!file.exists()) return "MISSING"
        if (!file.canRead()) return "UNREADABLE"
        return try {
            FileInputStream(file).use { input ->
                val header = ByteArray(12)
                val read = input.read(header)
                if (read < 8) return "TOO_SHORT($read)"
                val textPrefix = String(header, 0, read, Charsets.UTF_8).trimStart()
                when {
                    hasOrtMagic(header, read) -> "ORTM"
                    textPrefix.startsWith("<") -> "HTML/XML"
                    textPrefix.startsWith("{") -> "JSON"
                    textPrefix.startsWith("PK") -> "ZIP"
                    else -> "HEX:" + header.take(8).joinToString("") { "%02x".format(it) }
                }
            }
        } catch (t: Throwable) {
            "ERR:${t.javaClass.simpleName}"
        }
    }

    private fun writeDefaultConfigIfMissing(dir: File, variant: ModelVariant) {
        val cfg = File(dir, "config.json")
        if (!cfg.exists()) {
            cfg.writeText(
                """
                {
                  "model_type": "moonshine",
                  "variant": "${variant.modelId}",
                  "sample_rate": 16000,
                  "quantized": true,
                  "supports_keyterms": ${variant.supportsKeyterms}
                }
                """.trimIndent()
            )
        }
    }

    private fun mirrorToUserVisibleStorage(
        sourceDir: File,
        customTreeUri: String?,
        variant: ModelVariant
    ) {
        val allFiles = (requiredFilesFor(variant) + OPTIONAL_MODEL_FILES)
            .distinct()
            .map { File(sourceDir, it) }
            .filter { it.exists() }

        if (!customTreeUri.isNullOrBlank()) {
            if (writeFilesToSafTree(Uri.parse(customTreeUri), allFiles)) return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            deleteMediaStoreCopies(variant)
            val publicDir = getPublicDownloadsModelDir(variant)
            val relativePath = "$PUBLIC_RELATIVE_BASE/${variant.folderName}/"
            allFiles.forEach { srcFile ->
                runCatching {
                    val existing = File(publicDir, srcFile.name)
                    if (existing.exists() && existing.canWrite()) existing.delete()
                }
                var wroteViaMediaStore = false
                try {
                    val mime = if (srcFile.name.endsWith(".json")) "application/json" else "application/octet-stream"
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, srcFile.name)
                        put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { out ->
                            srcFile.inputStream().use { input -> input.copyTo(out) }
                        }
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                        wroteViaMediaStore = true
                    }
                } catch (_: Throwable) {
                }
                if (!wroteViaMediaStore) {
                    runCatching {
                        publicDir.mkdirs()
                        val dst = File(publicDir, srcFile.name)
                        if (srcFile.absolutePath != dst.absolutePath) {
                            srcFile.copyTo(dst, overwrite = true)
                        }
                    }
                }
            }
        } else {
            val publicDir = getPublicDownloadsModelDir(variant).apply { mkdirs() }
            copyModelFiles(sourceDir, publicDir, variant)
        }
    }

    private fun writeFilesToSafTree(treeUri: Uri, files: List<File>): Boolean {
        return try {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            files.forEach { file ->
                val createdUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentDocUri,
                    "application/octet-stream",
                    file.name
                )
                if (createdUri != null) {
                    context.contentResolver.openOutputStream(createdUri)?.use { out ->
                        file.inputStream().use { input -> input.copyTo(out) }
                    }
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun deleteMediaStoreCopies(variant: ModelVariant) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                context.contentResolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                    arrayOf("%ALAWNI VOICE/Models/${variant.folderName}%")
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                    } else null
                } ?: uri.lastPathSegment
        } catch (_: Throwable) {
            uri.lastPathSegment
        }
    }
}
