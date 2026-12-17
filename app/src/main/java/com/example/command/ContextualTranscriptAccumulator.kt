package com.example.command

import com.example.data.local.CommandAliasEntity

data class ContextualResolution(
    val combinedText: String,
    val parsedCommand: ParsedCommand?,
    val awaitingContinuation: Boolean,
    val heldPrefix: String?
)

class ContextualTranscriptAccumulator(
    private val contextWindowMs: Long = DEFAULT_CONTEXT_WINDOW_MS
) {
    companion object {
        const val DEFAULT_CONTEXT_WINDOW_MS = 6_000L

        private val INCOMPLETE_STARTERS = setOf(
            "open", "open the",
            "launch", "launch the",
            "start", "start the",
            "show", "show the",
            "close", "close the",
            "exit", "exit the",
            "quit", "quit the",
            "leave", "leave the",
            "click", "click on",
            "tap", "tap on",
            "press", "press on",
            "type", "write", "enter",
            "turn", "turn on", "turn off", "turn on the", "turn off the",
            "switch", "switch on", "switch off",
            "take", "take a",
            "go", "move",
            "increase", "decrease",
            "volume", "play", "pause", "resume", "read"
        )

        fun mergePhrases(first: String, second: String): String {
            val a = first.trim()
            val b = second.trim()
            if (a.isBlank()) return b
            if (b.isBlank()) return a

            val aWords = a.split(Regex("\\s+")).filter { it.isNotBlank() }
            val bWords = b.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (aWords.isEmpty()) return b
            if (bWords.isEmpty()) return a

            // If The prior transcript contained overlapping words the end of A at the start of B, deduplicate overlap (up to 3 words)
            val maxOverlap = minOf(3, aWords.size, bWords.size)
            for (overlap in maxOverlap downTo 1) {
                val tailA = aWords.takeLast(overlap).map { it.lowercase().trimEnd('.', ',', '!', '?') }
                val headB = bWords.take(overlap).map { it.lowercase().trimEnd('.', ',', '!', '?') }
                if (tailA == headB) {
                    val remaining = bWords.drop(overlap)
                    return if (remaining.isEmpty()) a else (aWords + remaining).joinToString(" ")
                }
            }

            // If B completely contains A as a prefix (streaming hypothesis expanded), prefer B
            val normA = TextNormalizer.normalize(a)
            val normB = TextNormalizer.normalize(b)
            if (normA.isNotBlank() && normB.startsWith("$normA ")) {
                return b
            }

            return "$a $b"
        }

        fun combineOrderedSegments(segments: Collection<String>): String {
            var acc = ""
            for (seg in segments) {
                val clean = seg.trim()
                if (clean.isBlank()) continue
                acc = if (acc.isBlank()) clean else mergePhrases(acc, clean)
            }
            return acc
        }
    }

    private var pendingPrefix: String? = null
    private var pendingTimestampMs: Long = 0L

    fun getActivePendingPrefix(nowMs: Long = System.currentTimeMillis()): String? {
        val current = pendingPrefix ?: return null
        if (nowMs - pendingTimestampMs > contextWindowMs) {
            pendingPrefix = null
            pendingTimestampMs = 0L
            return null
        }
        return current
    }

    fun clearPendingContext() {
        pendingPrefix = null
        pendingTimestampMs = 0L
    }

    fun previewCombinedText(
        liveText: String,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val activePrefix = getActivePendingPrefix(nowMs)
        return if (activePrefix.isNullOrBlank()) {
            liveText.trim()
        } else {
            mergePhrases(activePrefix, liveText)
        }
    }

    fun isIncompleteCommandPrefix(
        text: String,
        aliases: List<CommandAliasEntity>
    ): Boolean {
        val norm = TextNormalizer.normalize(text)
        if (norm.isBlank()) return false

        // If it already matches an exact executable alias (like "Mute" or "Camera"), it is complete
        if (aliases.any { it.normalizedPhrase == norm }) {
            return false
        }

        if (norm in INCOMPLETE_STARTERS) {
            return true
        }

        // Also treat as incomplete if it forms the prefix of a longer multi-word alias (e.g., "take a" -> "take a screenshot")
        return aliases.any { it.normalizedPhrase.startsWith("$norm ") }
    }

    fun resolve(
        utteranceText: String,
        aliases: List<CommandAliasEntity>,
        parser: CommandParser,
        asrConfidence: Float = 0.92f,
        nowMs: Long = System.currentTimeMillis()
    ): ContextualResolution {
        val cleanInput = utteranceText.trim()
        if (cleanInput.isBlank()) {
            val active = getActivePendingPrefix(nowMs)
            return ContextualResolution(
                combinedText = active.orEmpty(),
                parsedCommand = null,
                awaitingContinuation = active != null,
                heldPrefix = active
            )
        }

        val activePrefix = getActivePendingPrefix(nowMs)
        if (!activePrefix.isNullOrBlank()) {
            val merged = mergePhrases(activePrefix, cleanInput)
            val mergedParsed = parser.parse(merged, aliases, asrConfidence)
            if (mergedParsed != null) {
                clearPendingContext()
                return ContextualResolution(
                    combinedText = merged,
                    parsedCommand = mergedParsed,
                    awaitingContinuation = false,
                    heldPrefix = null
                )
            }

            if (isIncompleteCommandPrefix(merged, aliases)) {
                pendingPrefix = merged
                pendingTimestampMs = nowMs
                return ContextualResolution(
                    combinedText = merged,
                    parsedCommand = null,
                    awaitingContinuation = true,
                    heldPrefix = merged
                )
            }

            // Fallback: user may have changed intent and spoken a full standalone command
            val standaloneParsed = parser.parse(cleanInput, aliases, asrConfidence)
            if (standaloneParsed != null) {
                clearPendingContext()
                return ContextualResolution(
                    combinedText = cleanInput,
                    parsedCommand = standaloneParsed,
                    awaitingContinuation = false,
                    heldPrefix = null
                )
            }

            clearPendingContext()
            return ContextualResolution(
                combinedText = merged,
                parsedCommand = null,
                awaitingContinuation = false,
                heldPrefix = null
            )
        }

        // No prior context held
        if (isIncompleteCommandPrefix(cleanInput, aliases)) {
            pendingPrefix = cleanInput
            pendingTimestampMs = nowMs
            return ContextualResolution(
                combinedText = cleanInput,
                parsedCommand = null,
                awaitingContinuation = true,
                heldPrefix = cleanInput
            )
        }

        val parsed = parser.parse(cleanInput, aliases, asrConfidence)
        return ContextualResolution(
            combinedText = cleanInput,
            parsedCommand = parsed,
            awaitingContinuation = false,
            heldPrefix = null
        )
    }
}
