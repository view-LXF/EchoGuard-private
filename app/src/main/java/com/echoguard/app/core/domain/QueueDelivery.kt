package com.echoguard.app.core.domain

import com.echoguard.app.core.domain.PinyinFuzzyMatcher.MatchEvaluation
import java.text.Normalizer

/** Last delivery check, separate from recognition and the frozen queue comparison. */
internal object QueueDelivery {
    // Compatibility folding is a veto only. Never manufacture a positive reading
    // from a spelling that the recognizer did not actually return.
    private val spacedLetter = Regex("""(?<=[A-Za-z])[\s·•・.‐–—-]+(?=[0-9零〇幺一二两三四五六七八九十百千万])""")

    private fun mentions(text: String, task: WatchTask): List<QueueNumberMatcher.SpokenNumber> {
        val code = QueueNumberMatcher.ticketCode(task) ?: return emptyList()
        return QueueNumberMatcher.extract(text).filter { it.prefix + it.digits + it.suffix == code }
    }

    /** Never cancel a customer call just because its destination is mentioned later. */
    fun repeatedLocation(text: String, task: WatchTask): Boolean {
        if (text.isBlank()) return false
        val found = mentions(text, task)
        return found.any { it.repeatedPlaceMarker } &&
            found.none { !it.repeatedPlaceMarker && !it.hasPlaceSuffix &&
                !it.isContextualNonIdentifier(task) && it.isRightBoundaryClosed }
    }

    fun primary(candidate: MatchEvaluation): MatchEvaluation? = assess(candidate, requireEvidence = true)

    // Kept for replay of the 1f86a5f comparison. Live callers always require role evidence.
    internal fun assess(candidate: MatchEvaluation, requireEvidence: Boolean,
        protectBare: Boolean = true): MatchEvaluation? {
        val match = QueueGuard.primary(candidate) ?: return null
        val code = QueueGuard.key(match.task)
        if (code == null) {
            // A flight or other compound identifier need not end in a customer
            // role. Only explicit withdrawal or a counter can cancel its match.
            if (!protectBare) return match
            val exact = mentions(match.matchedSnippet, match.task)
            return match.takeUnless { exact.isNotEmpty() && exact.all {
                it.withdrawn || it.hasPlaceSuffix || it.repeatedPlaceMarker || it.isContextualNonIdentifier(match.task)
            } }
        }
        val bare = protectBare && code.first().isDigit()
        val found = mentions(match.matchedSnippet, match.task)
        val calls = found.filterNot {
            (protectBare && it.withdrawn) || it.hasPlaceSuffix || it.repeatedPlaceMarker ||
                it.isContextualNonIdentifier(match.task) ||
                (bare && it.numericLead != QueueNumberMatcher.NumericLead.DIRECT &&
                    it.numericLead != QueueNumberMatcher.NumericLead.ORDINAL)
        }
        if (calls.isEmpty()) return null
        if (match.level != MatchLevel.HIGH_CONFIDENCE ||
            calls.any { it.isRightBoundaryClosed && !it.ambiguousCall &&
                (!bare || it.numericLead == QueueNumberMatcher.NumericLead.DIRECT) &&
                (!requireEvidence || it.hasCallEvidence) }) return match
        // A homophone, bare arrival or unexplained suffix may still merit a manual check.
        val score = minOf(match.confidence, .80f, match.task.highConfidenceThreshold - .01f)
        if (score < match.task.fuzzyAlertThreshold) return null
        return match.copy(confidence = score, level = MatchLevel.FUZZY_SUSPECT)
    }

    // A decoder can omit 号. Compatibility folding is only a veto. A separate
    // customer in the original text must not be manufactured by normalization.
    private val customerCode = Regex(
        // A stray Latin character inside a noisy word does not identify a different
        // customer. Require a call boundary before vetoing a manual letter review.
        """(?:^|请|轮到|叫到|叫号|排号|下一位|下一个|取餐号|就诊号|和|与|及|[，,。、；;])(?:是|为)?[，,：:]*""" +
            """([A-Za-z])([0-9零〇幺一二两三四五六七八九十百千万]{2,8})号?(?:顾客|旅客|乘客|患者|客人|先生|女士)"""
    )

    private fun customerCodes(text: String): Sequence<String> = customerCode.findAll(text).mapNotNull {
        val digits = QueueNumberMatcher.parseChineseNumber(it.groupValues[2]) ?: return@mapNotNull null
        it.groupValues[1].uppercase() + digits
    }

    private fun contradictsCustomer(text: String, task: WatchTask, code: String): Boolean {
        if (text.isBlank()) return false
        val canCorrect = '为' in text
        val hasLetter = text.any { it in 'A'..'Z' || it in 'a'..'z' || it in 'Ａ'..'Ｚ' || it in 'ａ'..'ｚ' }
        if (!canCorrect && !hasLetter) return false
        val found = mentions(text, task)
        if (found.any { !it.withdrawn && !it.hasPlaceSuffix && !it.repeatedPlaceMarker &&
                !it.isContextualNonIdentifier(task) && it.isRightBoundaryClosed && it.hasCallEvidence &&
                (it.prefix.isNotEmpty() || it.numericLead == QueueNumberMatcher.NumericLead.DIRECT ||
                    it.numericLead == QueueNumberMatcher.NumericLead.ORDINAL) }) return false
        if (found.any { it.withdrawn }) return true
        if (!hasLetter || customerCodes(text).any { it == code }) return false
        val folded = Normalizer.normalize(text, Normalizer.Form.NFKC)
            .filterNot(Char::isWhitespace).replace(spacedLetter, "")
        return customerCodes(folded).any { it != code }
    }

    /** An explicit letter for the same suffix cannot be removed by a second decoder.
     * A separate, complete call for the numeric ticket in the same text still counts. */
    fun blocksBareReview(task: WatchTask, reviewed: String, vararg prior: String,
        fixedPair: Boolean = false): Boolean {
        val code = QueueGuard.key(task) ?: return false
        if (contradictsCustomer(reviewed, task, code) || prior.any { contradictsCustomer(it, task, code) }) return true
        if (code.first().isLetter()) return false
        fun calls(text: String) = QueueNumberMatcher.extract(text).filter {
            it.digits == code && !it.withdrawn && !it.hasPlaceSuffix && !it.repeatedPlaceMarker && !it.isContextualNonIdentifier(task)
        }
        fun supported(n: QueueNumberMatcher.SpokenNumber) =
            n.prefix.isEmpty() && n.suffix.isEmpty() && n.isRightBoundaryClosed &&
                (n.numericLead == QueueNumberMatcher.NumericLead.DIRECT ||
                    n.numericLead == QueueNumberMatcher.NumericLead.ORDINAL)
        // queue_pair has already checked two exact fixed-vocabulary identifiers.
        // Its displayed text is the raw primary, not the evidence used to choose it.
        if (!fixedPair && calls(reviewed).none {
                supported(it) || (it.numericLead == QueueNumberMatcher.NumericLead.SINGLE_SYLLABLE &&
                    it.hasCallAction && it.isRightBoundaryClosed && it.prefix.isEmpty() && it.suffix.isEmpty() &&
                    prior.none { previous -> previous.filterNot(Char::isWhitespace) == reviewed.filterNot(Char::isWhitespace) })
            }) return true
        return prior.any { text ->
            val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).replace(spacedLetter, "")
            // A direction alone can be a misheard 轮到. Require an actual place
            // marker or a competing identifier to veto a clear manual reading.
            val other = QueueNumberMatcher.extract(normalized).any {
                it.digits == code && (it.prefix.isNotEmpty() || it.suffix.isNotEmpty() ||
                    it.hasPlaceSuffix || it.repeatedPlaceMarker)
            }
            other && calls(text).none(::supported)
        }
    }

    /** Quiet mode has no reference subtitles. A conflicting primary also blocks both
     * DialectReviewPolicy branches, including corroboratesPrefix. Check *all* tasks before
     * skipping that decoder, even if noise review itself is limited to eight numbers. */
    fun skipQuietReview(mode: MonitoringMode, strict: Boolean, primary: String, tasks: List<WatchTask>,
        now: Long, letterReview: Boolean): Boolean =
        mode == MonitoringMode.QUIET_WAIT && strict && skipNoise(primary, tasks, now, letterReview)

    /** Skip only if every active task is blocked by all earlier and later noise-review paths.
     * The optional letter path can corroborate an ordinal, so it cannot take this shortcut. */
    fun skipNoise(primary: String, tasks: List<WatchTask>, now: Long, letterReview: Boolean): Boolean {
        if (letterReview || primary.isBlank() || tasks.isEmpty()) return false
        return tasks.all {
            !it.isActive || it.isExpired(now) || (QueueGuard.key(it) != null && QueueGuard.conflict(primary, it))
        }
    }
}
