package com.example
import com.example.speech.ModelVariant
import org.junit.Assert.*
import org.junit.Test

class ModelStorageAndIntegrityTest {
 @Test fun onlyEnglishParakeetModelIsSelectable(){
  assertEquals(1,ModelVariant.entries.size)
  assertEquals(ModelVariant.PARAKEET,ModelVariant.entries.single())
  assertTrue(ModelVariant.PARAKEET.displayName.contains("English"))
  assertTrue(ModelVariant.PARAKEET.modelId.contains("parakeet"))
 }
 @Test fun legacyPreferencesResolveToParakeetOnly(){
  assertEquals(ModelVariant.PARAKEET,ModelVariant.fromNameOrDefault(null))
  assertEquals(ModelVariant.PARAKEET,ModelVariant.fromNameOrDefault("moonshine-tiny-streaming-en"))
  assertFalse(ModelVariant.PARAKEET.modelId.contains("moonshine"))
 }
}