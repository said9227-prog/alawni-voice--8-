package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.speech.ModelDownloadManager
import com.example.speech.ModelStorageManager
import com.example.speech.ModelVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ModelStorageAndIntegrityTest {

    private fun createValidOrtBytes(size: Int = 600_000): ByteArray {
        val bytes = ByteArray(size) { 0x10 }
        bytes[0] = 0x14
        bytes[4] = 'O'.code.toByte()
        bytes[5] = 'R'.code.toByte()
        bytes[6] = 'T'.code.toByte()
        bytes[7] = 'M'.code.toByte()
        return bytes
    }

    @Test
    fun `fresh install has no bundled model and verification reports missing files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ModelStorageManager(context)
        ModelVariant.entries.forEach { variant ->
            storage.getInternalModelDir(variant).deleteRecursively()
            storage.getPublicDownloadsModelDir(variant).deleteRecursively()
        }

        assertFalse(storage.hasAllRequiredFiles())
        val report = storage.verifyDirectory(storage.getInternalModelDir())
        assertFalse(report.isValid)
        assertEquals(3, report.missingFiles.size)
    }

    @Test
    fun `integrity verification detects corrupt html download masquerading as ort`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ModelStorageManager(context)
        val tempDir = File(context.cacheDir, "test_corrupt_model").apply {
            deleteRecursively()
            mkdirs()
        }

        File(tempDir, "encoder_model.ort").writeBytes(("<html>404</html>" + "x".repeat(600_000)).toByteArray())
        File(tempDir, "decoder_model_merged.ort").writeBytes(createValidOrtBytes())
        File(tempDir, "tokenizer.bin").writeBytes(ByteArray(20_000) { 0x11 })

        val report = storage.verifyDirectory(tempDir)
        assertFalse(report.isValid)
        assertTrue(report.corruptFiles.any { it.contains("encoder_model.ort") })
        tempDir.deleteRecursively()
    }

    @Test
    fun `integrity verification rejects non-ORTM binary such as renamed onnx file`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ModelStorageManager(context)
        val tempDir = File(context.cacheDir, "test_non_ortm_model").apply {
            deleteRecursively()
            mkdirs()
        }

        File(tempDir, "encoder_model.ort").writeBytes(ByteArray(600_000) { 0x08 })
        File(tempDir, "decoder_model_merged.ort").writeBytes(createValidOrtBytes())
        File(tempDir, "tokenizer.bin").writeBytes(ByteArray(20_000) { 0x11 })

        val report = storage.verifyDirectory(tempDir)
        assertFalse(report.isValid)
        assertTrue(report.corruptFiles.any { it.contains("expected ORTM header") })
        tempDir.deleteRecursively()
    }

    @Test
    fun `integrity verification validates binary model files and sha256 checksums`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ModelStorageManager(context)
        val tempDir = File(context.cacheDir, "test_valid_model").apply {
            deleteRecursively()
            mkdirs()
        }

        val enc = File(tempDir, "encoder_model.ort").apply { writeBytes(createValidOrtBytes()) }
        val dec = File(tempDir, "decoder_model_merged.ort").apply { writeBytes(createValidOrtBytes()) }
        val tok = File(tempDir, "tokenizer.bin").apply { writeBytes(ByteArray(25_000) { 0x54 }) }

        val checksums = mapOf(
            "encoder_model.ort" to storage.sha256OfFile(enc),
            "decoder_model_merged.ort" to storage.sha256OfFile(dec),
            "tokenizer.bin" to storage.sha256OfFile(tok)
        )

        val validReport = storage.verifyDirectory(tempDir, checksums)
        assertTrue(validReport.isValid)
        assertTrue(validReport.runtimeCompatible)

        val mismatchReport = storage.verifyDirectory(
            tempDir,
            checksums + ("tokenizer.bin" to "0000000000000000")
        )
        assertFalse(mismatchReport.isValid)
        assertTrue(mismatchReport.corruptFiles.any { it.contains("SHA-256 mismatch") })
        tempDir.deleteRecursively()
    }

    @Test
    fun `discover and resolve model placed directly in Download folder`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ModelStorageManager(context)
        storage.getInternalModelDir(ModelVariant.TINY_STANDARD).deleteRecursively()
        val downloadDir = storage.getPublicDownloadsModelDir(ModelVariant.TINY_STANDARD).apply {
            deleteRecursively()
            mkdirs()
        }

        File(downloadDir, "encoder_model.ort").writeBytes(createValidOrtBytes())
        File(downloadDir, "decoder_model_merged.ort").writeBytes(createValidOrtBytes())
        File(downloadDir, "tokenizer.bin").writeBytes(ByteArray(25_000) { 0x54 })

        assertTrue(storage.hasAllRequiredFiles(ModelVariant.TINY_STANDARD))
        assertEquals(
            downloadDir.absolutePath,
            storage.resolveActiveModelDirectory(ModelVariant.TINY_STANDARD).absolutePath
        )
        assertEquals(
            downloadDir.absolutePath,
            storage.getDisplayStorageLocation(null, ModelVariant.TINY_STANDARD)
        )

        downloadDir.deleteRecursively()
    }

    @Test
    fun `streaming variant requires all 8 files including streaming_config json`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = ModelStorageManager(context)
        val dir = storage.getInternalModelDir(ModelVariant.TINY_STREAMING).apply {
            deleteRecursively()
            mkdirs()
        }

        File(dir, "encoder.ort").writeBytes(createValidOrtBytes(600_000))
        File(dir, "decoder_kv.ort").writeBytes(createValidOrtBytes(600_000))
        File(dir, "cross_kv.ort").writeBytes(createValidOrtBytes(150_000))
        File(dir, "frontend.model.ort").writeBytes(createValidOrtBytes(10_000))
        File(dir, "frontend.weights.ort").writeBytes(createValidOrtBytes(150_000))
        File(dir, "adapter.ort").writeBytes(createValidOrtBytes(150_000))
        File(dir, "tokenizer.bin").writeBytes(ByteArray(25_000) { 0x54 })
        File(dir, "streaming_config.json").writeText("{\"sample_rate\":16000,\"streaming\":true,\"pad_to_256\":false}")

        val report = storage.verifyDirectory(dir, variant = ModelVariant.TINY_STREAMING)
        assertTrue("Expected streaming valid: ${report.summary}", report.isValid)
        assertEquals(ModelVariant.TINY_STREAMING, report.variant)
        assertTrue(ModelVariant.TINY_STREAMING in storage.detectInstalledVariants())
        assertEquals(ModelVariant.TINY_STREAMING, storage.resolveBestInstalledVariant(ModelVariant.TINY_STREAMING))

        dir.deleteRecursively()
    }

    @Test
    fun `native manifest parser supports download_url and excludes broken urls`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ModelDownloadManager(ModelStorageManager(context))
        val sampleJson = """
            {
              "groups": [
                {
                  "base_url": "https://download.moonshine.ai/model/tiny-en/quantized/tiny-en",
                  "files": [
                    {"name": "encoder_model.ort", "download_url": "https://download.moonshine.ai/model/tiny-en/quantized/tiny-en/encoder_model.ort", "size": 13281600},
                    {"name": "decoder_model_merged.ort", "size": 30412256},
                    {"name": "tokenizer.bin", "size": 249974}
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsed = manager.parseNativeDependencyManifest(sampleJson, ModelVariant.TINY_STANDARD)
        assertEquals(3, parsed.size)
        assertTrue(parsed.all { it.urls.isNotEmpty() && it.urls.none { u -> u.contains("/ort/") } })
        assertEquals(
            "https://download.moonshine.ai/model/tiny-en/quantized/tiny-en/encoder_model.ort",
            parsed[0].urls.first()
        )
    }

    @Test
    fun `streaming download resolver provides all 8 official files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ModelDownloadManager(ModelStorageManager(context))
        val files = manager.resolveOfficialTinyFiles(ModelVariant.TINY_STREAMING)
        assertEquals(8, files.size)
        assertTrue(files.any { it.name == "streaming_config.json" })
        assertTrue(files.any { it.name == "decoder_kv.ort" })
    }
}
