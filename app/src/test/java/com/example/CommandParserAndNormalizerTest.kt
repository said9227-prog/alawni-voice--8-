package com.example

import com.example.command.ActionType
import com.example.command.AppResolver
import com.example.command.CommandParser
import com.example.command.ContextualTranscriptAccumulator
import com.example.command.DefaultAliases
import com.example.command.DefaultKeyterms
import com.example.command.InstalledAppInfo
import com.example.command.TextNormalizer
import com.example.data.local.CommandAliasEntity
import com.example.speech.MoonshineEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserAndNormalizerTest {

    private val fakeAppResolver = object : AppResolver {
        private val apps = listOf(
            InstalledAppInfo("Camera", "camera", "com.android.camera2"),
            InstalledAppInfo("WhatsApp", "whatsapp", "com.whatsapp"),
            InstalledAppInfo("YouTube", "youtube", "com.google.android.youtube"),
            InstalledAppInfo("Settings", "settings", "com.android.settings"),
            InstalledAppInfo("Chrome", "chrome", "com.android.chrome")
        )

        override fun findBestMatch(query: String): InstalledAppInfo? {
            val raw = query.trim()
            apps.firstOrNull { it.packageName.equals(raw, ignoreCase = true) }?.let { return it }
            val q = TextNormalizer.normalize(query)
            return apps.firstOrNull { it.normalizedLabel == q }
        }

        override fun getAllInstalledApps(): List<InstalledAppInfo> = apps
    }

    private val parser = CommandParser(fakeAppResolver)
    private val defaultAliases = DefaultAliases.createSeedList()

    @Test
    fun `normalizer strips polite fillers and fixes compound words`() {
        assertEquals("open whatsapp", TextNormalizer.normalize("Please, could you open Whats App?!"))
        assertEquals("turn on flashlight", TextNormalizer.normalize("Hey Alawni turn on flash light."))
        assertEquals("take screenshot", TextNormalizer.normalize("Kindly take screen shot!"))
    }

    @Test
    fun `open camera variants all resolve to OPEN_APP camera`() {
        val variants = listOf("Open camera.", "Launch camera", "Start camera", "Camera", "Cam", "Show camera")
        for (phrase in variants) {
            val parsed = parser.parse(phrase, defaultAliases)
            assertNotNull("Expected match for $phrase", parsed)
            assertEquals(ActionType.OPEN_APP, parsed?.action)
            assertEquals("com.android.camera2", parsed?.packageName)
        }
    }

    @Test
    fun `open whatsapp with polite prefix produces structured json`() {
        val parsed = parser.parse("Please open WhatsApp.", defaultAliases)
        assertNotNull(parsed)
        assertEquals(ActionType.OPEN_APP, parsed?.action)
        assertEquals("com.whatsapp", parsed?.packageName)
        assertTrue(parsed?.jsonPayload?.contains("\"package\":\"com.whatsapp\"") == true)
    }

    @Test
    fun `uninstalled app still parses target with null package so executor reports missing app`() {
        val parsed = parser.parse("Open Telegram", defaultAliases)
        assertNotNull(parsed)
        assertEquals(ActionType.OPEN_APP, parsed?.action)
        assertEquals("telegram", parsed?.target)
        assertNull(parsed?.packageName)
    }

    @Test
    fun `flashlight commands map to ON and OFF states`() {
        val on = parser.parse("Turn on flashlight", defaultAliases)
        val off = parser.parse("Turn off flashlight", defaultAliases)
        assertEquals(ActionType.FLASHLIGHT_ON, on?.action)
        assertTrue(on?.jsonPayload?.contains("\"state\":\"ON\"") == true)
        assertEquals(ActionType.FLASHLIGHT_OFF, off?.action)
        assertTrue(off?.jsonPayload?.contains("\"state\":\"OFF\"") == true)
    }

    @Test
    fun `close current app and named app parse safely`() {
        val closeCurrent = parser.parse("Leave this application", defaultAliases)
        assertEquals(ActionType.CLOSE_CURRENT_APP, closeCurrent?.action)

        val closeWhatsapp = parser.parse("Close WhatsApp", defaultAliases)
        assertEquals(ActionType.CLOSE_APP, closeWhatsapp?.action)
        assertEquals("com.whatsapp", closeWhatsapp?.packageName)
    }

    @Test
    fun `custom user alias overrides and extends commands`() {
        val custom = defaultAliases + CommandAliasEntity(
            id = 999,
            phrase = "Snap a photo",
            normalizedPhrase = TextNormalizer.normalize("Snap a photo"),
            actionType = ActionType.OPEN_APP.name,
            actionTarget = "camera"
        )
        val parsed = parser.parse("Snap a photo", custom)
        assertNotNull(parsed)
        assertEquals(ActionType.OPEN_APP, parsed?.action)
        assertEquals("com.android.camera2", parsed?.packageName)
    }

    @Test
    fun `package-bound open and close app aliases from installed apps picker resolve package`() {
        val pickerAliases = defaultAliases + listOf(
            CommandAliasEntity(
                id = 1001,
                phrase = "Launch Messaging",
                normalizedPhrase = TextNormalizer.normalize("Launch Messaging"),
                actionType = ActionType.OPEN_APP.name,
                actionTarget = "com.whatsapp"
            ),
            CommandAliasEntity(
                id = 1002,
                phrase = "Shut Messaging",
                normalizedPhrase = TextNormalizer.normalize("Shut Messaging"),
                actionType = ActionType.CLOSE_APP.name,
                actionTarget = "com.whatsapp"
            )
        )
        val openParsed = parser.parse("Launch Messaging", pickerAliases)
        assertEquals(ActionType.OPEN_APP, openParsed?.action)
        assertEquals("com.whatsapp", openParsed?.packageName)

        val closeParsed = parser.parse("Shut Messaging", pickerAliases)
        assertEquals(ActionType.CLOSE_APP, closeParsed?.action)
        assertEquals("com.whatsapp", closeParsed?.packageName)
    }

    @Test
    fun `keyterm sanitizer strips commas and deduplicates case-insensitively`() {
        val sanitized = MoonshineEngine.sanitizeKeyterms(
            listOf("Camera, Settings", "whatsapp", "  WhatsApp  ", "Open   Camera", "", " , ")
        )
        assertEquals(listOf("Camera Settings", "whatsapp", "Open Camera"), sanitized)

        val seeds = DefaultKeyterms.createSeedList().map { it.term }
        assertTrue("Camera" in seeds)
        assertTrue("WhatsApp" in seeds)
        assertTrue("Flashlight" in seeds)
        assertTrue("Settings" in seeds)
        assertTrue("Open Camera" in seeds)
        assertTrue("Close Camera" in seeds)
    }

    @Test
    fun `contextual accumulator retains Open and combines with Camera a second later`() {
        val acc = ContextualTranscriptAccumulator(contextWindowMs = 6_000L)

        val first = acc.resolve("Open", defaultAliases, parser, nowMs = 1_000L)
        assertTrue(first.awaitingContinuation)
        assertNull(first.parsedCommand)
        assertEquals("Open", first.heldPrefix)

        val second = acc.resolve("Camera", defaultAliases, parser, nowMs = 2_000L)
        assertFalse(second.awaitingContinuation)
        assertEquals("Open Camera", second.combinedText)
        assertEquals(ActionType.OPEN_APP, second.parsedCommand?.action)
        assertEquals("com.android.camera2", second.parsedCommand?.packageName)
    }

    @Test
    fun `contextual accumulator preserves Close intent before Camera and handles multi-step Turn on Flashlight`() {
        val acc = ContextualTranscriptAccumulator(contextWindowMs = 6_000L)

        val closeFirst = acc.resolve("Close", defaultAliases, parser, nowMs = 1_000L)
        assertTrue(closeFirst.awaitingContinuation)
        val closeSecond = acc.resolve("Camera", defaultAliases, parser, nowMs = 2_200L)
        assertEquals(ActionType.CLOSE_APP, closeSecond.parsedCommand?.action)
        assertEquals("com.android.camera2", closeSecond.parsedCommand?.packageName)

        val step1 = acc.resolve("Turn", defaultAliases, parser, nowMs = 3_000L)
        assertTrue(step1.awaitingContinuation)
        val step2 = acc.resolve("on", defaultAliases, parser, nowMs = 3_800L)
        assertTrue(step2.awaitingContinuation)
        assertEquals("Turn on", step2.heldPrefix)
        val step3 = acc.resolve("flashlight", defaultAliases, parser, nowMs = 4_500L)
        assertFalse(step3.awaitingContinuation)
        assertEquals(ActionType.FLASHLIGHT_ON, step3.parsedCommand?.action)
    }

    @Test
    fun `streaming segment merger deduplicates overlapping boundary words and expires stale context`() {
        assertEquals(
            "Open Camera",
            ContextualTranscriptAccumulator.combineOrderedSegments(listOf("Open", "Camera"))
        )
        assertEquals(
            "Open Camera",
            ContextualTranscriptAccumulator.combineOrderedSegments(listOf("Open", "Open Camera"))
        )

        val acc = ContextualTranscriptAccumulator(contextWindowMs = 5_000L)
        acc.resolve("Open", defaultAliases, parser, nowMs = 1_000L)
        assertNull(acc.getActivePendingPrefix(nowMs = 7_000L))
    }

    @Test
    fun `unknown speech returns null and never triggers random action`() {
        assertNull(parser.parse("What is the weather in Tokyo tomorrow", defaultAliases))
        assertNull(parser.parse("rm -rf /", defaultAliases))
    }
}
