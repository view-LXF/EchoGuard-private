package com.echoguard.app.core.domain

import com.echoguard.app.core.audio.NoiseReviewFilter
import com.echoguard.app.core.audio.QueueRetryAudio

data class NoiseReviewResult(
    val match: PinyinFuzzyMatcher.MatchEvaluation? = null,
    val reviewedText: String = "",
    val path: String = "",
    val rawAlternatives: List<String> = emptyList(),
    val filteredAlternatives: List<String> = emptyList()
) {
    val label: String get() = when (path) {
        "queue_prefix" -> "字母和数字经两路识别核对，请确认原声"
        "queue_retry" -> "降噪慢速重读得到完整号码，请听原声核对"
        "queue_pair" -> "原声与降噪版读号一致，请听原声核对"
        "consensus" -> "候选结果复核，仅供核对"
        else -> "降噪复核，仅供核对"
    }
}

object NoiseReviewPipeline {
    fun run(primary: String, raw: ShortArray, tasks: List<WatchTask>, now: Long,
        transcribe: (ShortArray) -> String, alternatives: (ShortArray) -> List<String>,
        queueDecoder: ((ShortArray) -> String)? = null,
        strictQueue: Boolean = false, dialectText: String = "",
        letterReview: Boolean = false, retryDecoder: ((ShortArray) -> String)? = null,
        mayContinue: () -> Boolean = { true }): NoiseReviewResult {
        if (!mayContinue()) return NoiseReviewResult(path = "cancelled")
        if (strictQueue && QueueDelivery.skipNoise(primary, tasks, now, letterReview))
            return NoiseReviewResult(path = "contradiction")
        // A native call already in progress has to finish. Never start the next one for
        // a stopped session or let a result past the deadline after a long decode.
        val filtered = NoiseReviewFilter.process(raw)
        return try {
            val inputs = Inputs(
                cleanedText = { if (mayContinue()) transcribe(filtered) else "" },
                rawCandidates = { if (mayContinue()) alternatives(raw) else emptyList() },
                cleanCandidates = { if (mayContinue()) alternatives(filtered) else emptyList() },
                fixed = queueDecoder?.let { decode -> { clean ->
                    if (mayContinue()) decode(if (clean) filtered else raw) else ""
                } },
                retry = retryDecoder?.let { decode -> {
                    if (!mayContinue()) "" else {
                        val slower = QueueRetryAudio.slower(filtered)
                        try { if (mayContinue()) decode(slower) else "" } finally { slower.fill(0) }
                    }
                } }
            )
            val result = decide(primary, tasks, now, strictQueue, dialectText, inputs, letterReview)
            if (mayContinue()) result else NoiseReviewResult(path = "cancelled")
        } finally { filtered.fill(0) }
    }

    /** Callbacks allow one decision path for live lazy inference and cached paired replay. */
    internal class Inputs(
        val cleanedText: () -> String,
        val rawCandidates: () -> List<String>,
        val cleanCandidates: () -> List<String>,
        val fixed: ((clean: Boolean) -> String)?,
        val retry: (() -> String)?
    )

    internal fun decide(primary: String, tasks: List<WatchTask>, now: Long, strictQueue: Boolean,
        dialectText: String, inputs: Inputs, letterReview: Boolean = false,
        deliveryRules: Boolean = true, protectBare: Boolean = true): NoiseReviewResult {
        // Keep the unprompted top transcript even if a fallback later selects an alternative.
        val cleaned = inputs.cleanedText()
        val result = evaluateViews(primary, tasks, now, strictQueue, dialectText, inputs, letterReview, cleaned)
        if (!strictQueue || !deliveryRules) return result
        val task = result.match?.task ?: return result
        if (QueueDelivery.repeatedLocation(primary, task) || QueueDelivery.repeatedLocation(dialectText, task) ||
            QueueDelivery.repeatedLocation(result.reviewedText, task))
            return result.copy(match = null, path = "location")
        // The optional prefix path already validates an ordinal against two fixed
        // readings and an unprompted letter. An ordinal alone isn't a fourth veto.
        if (protectBare && ((result.path != "queue_prefix" && QueueGuard.conflict(dialectText, task)) ||
                (cleaned != result.reviewedText && QueueGuard.conflict(cleaned, task))))
            return result.copy(match = null, path = "contradiction")
        if (protectBare && QueueDelivery.blocksBareReview(task, result.reviewedText, primary, dialectText,
                if (cleaned == result.reviewedText) "" else cleaned,
                fixedPair = result.path == "queue_pair"))
            return result.copy(match = null, path = "incomplete")
        if (protectBare && result.path == "consensus") {
            // This is a veto on an already selected pair. Rejecting a candidate
            // must not trigger a fresh, unrelated retry or resolve a task tie.
            val verified = NoiseReviewPolicy.chooseConsensus(result.rawAlternatives, result.filteredAlternatives,
                listOf(task), now) { text, target ->
                QueueGuard.acceptsReview(primary, text, target) &&
                    !QueueDelivery.repeatedLocation(text, target) &&
                    !QueueDelivery.blocksBareReview(target, text, primary, dialectText)
            }
            if (verified == null) return result.copy(match = null, path = "incomplete")
        }
        return result
    }

    private fun evaluateViews(primary: String, tasks: List<WatchTask>, now: Long, strictQueue: Boolean,
        dialectText: String, inputs: Inputs, letterReview: Boolean, reviewed: String): NoiseReviewResult {
        val ordinary = NoiseReviewPolicy.choose(primary, reviewed, tasks, now)
            ?.takeIf { !strictQueue || QueueGuard.acceptsReview(primary, reviewed, it.task) }
        if (ordinary != null) return NoiseReviewResult(ordinary, reviewed, "denoise")
        val rawCandidates = inputs.rawCandidates()
        val filteredCandidates = if (NoiseReviewPolicy.hasConsensusCandidate(rawCandidates, tasks, now))
            inputs.cleanCandidates() else emptyList()
        if (filteredCandidates.isNotEmpty()) {
            val match = NoiseReviewPolicy.chooseConsensus(rawCandidates, filteredCandidates, tasks, now)
                ?.takeIf { !strictQueue || QueueGuard.acceptsReview(primary, it.matchedSnippet, it.task) }
            if (match != null) return NoiseReviewResult(match, match.matchedSnippet, "consensus", rawCandidates, filteredCandidates)
        }
        val miss = NoiseReviewResult(reviewedText = reviewed, rawAlternatives = rawCandidates,
            filteredAlternatives = filteredCandidates)
        // All fallback paths share the same decoded views, including blank results.
        val rawFixed by lazy(LazyThreadSafetyMode.NONE) { inputs.fixed?.invoke(false).orEmpty() }
        val cleanFixed by lazy(LazyThreadSafetyMode.NONE) { inputs.fixed?.invoke(true).orEmpty() }
        val slow by lazy(LazyThreadSafetyMode.NONE) { inputs.retry?.invoke().orEmpty() }
        if (inputs.fixed != null && QueueCallReview.canCheck(primary, tasks, now)) {
            val rawCall = rawFixed
            val code = QueueCallReview.identifier(rawCall)
            if (code != null && tasks.any { QueueCallReview.eligible(it, now) && it.keyword.trim().equals(code, true) }) {
                val match = QueueCallReview.choose(primary, rawCall, cleanFixed, tasks, now)
                if (match != null && (!strictQueue || !QueueGuard.conflict(primary, match.task))) {
                    // Preserve primary subtitles instead of presenting the constrained output as a quote.
                    return miss.copy(match = match, reviewedText = primary, path = "queue_pair")
                }
            }
        }
        if (!strictQueue) return miss
        if (inputs.retry != null && tasks.any { QueueGuard.canRetry(primary, dialectText, it, now) }) {
            val retry = QueueGuard.chooseRetry(primary, dialectText, slow, tasks, now)
            if (retry != null) return miss.copy(match = retry, reviewedText = slow, path = "queue_retry")
        }
        if (!letterReview || inputs.fixed == null || dialectText.isBlank()) return miss
        val check = QueuePrefixReview.choose(
            primary, dialectText, tasks, now, { if (it) cleanFixed else rawFixed },
            if (inputs.retry != null) ({ slow }) else null
        ) ?: return miss
        return miss.copy(match = check, reviewedText = check.matchedSnippet, path = "queue_prefix")
    }
}
