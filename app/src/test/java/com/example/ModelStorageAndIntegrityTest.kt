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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelStorageAndIntegrityTest {
    @Test
    fun onlyEnglishParakeetModelIsSelectable() {
        assertEquals(1, ModelVariant.entries.size)
        assertEquals(ModelVariant.PARAKEET, ModelVariant.entries.single())
        assertTrue(ModelVariant.PARAKEET.displayName.contains("English"))
        assertTrue(ModelVariant.PARAKEET.modelId.contains("parakeet"))
        assertFalse(ModelVariant.PARAKEET.supportsKeyterms)
    }

    @Test
    fun legacyPreferencesResolveToParakeetOnly() {
        assertEquals(ModelVariant.PARAKEET, ModelVariant.fromNameOrDefault(null))
        assertEquals(ModelVariant.PARAKEET, ModelVariant.fromNameOrDefault("legacy-asr-package"))
    }

    @Test
    fun remoteManifestPinsTheFourParakeetFilesAndChecksums() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ModelDownloadManager(ModelStorageManager(context))
        val files = manager.resolveParakeetFiles()

        assertEquals(
            listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
            files.map { it.name }
        )
        assertEquals(listOf(131_113_202L, 3_955_863L, 1_411_403L, 9_953L), files.map { it.expectedSizeBytes })
        assertTrue(files.all { it.urls.single().startsWith("https://huggingface.co/krut42/") })
        assertTrue(files.all { it.knownSha256?.length == 64 })
        assertEquals(136_490_421L, files.sumOf { it.expectedSizeBytes })
    }
}
