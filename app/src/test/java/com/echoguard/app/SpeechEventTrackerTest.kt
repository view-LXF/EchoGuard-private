package com.echoguard.app

import com.echoguard.app.core.domain.*
import org.junit.Assert.*
import org.junit.Test

class SpeechEventTrackerTest {
    private val original = WatchTask("one", "A38", TaskCategory.QUEUE_NUMBER, expiresAtMs = null)
    private val edited = original.copy(keyword = "B24")
    private val other = original.copy(id = "two", keyword = "D27")
    private val tracker = SpeechEventTracker()

    private fun offer(task: WatchTask, end: Long, level: MatchLevel = MatchLevel.HIGH_CONFIDENCE) {
        tracker.offer(PinyinFuzzyMatcher.MatchEvaluation(task, .95f, level, "请${task.keyword}号取餐"), end)
    }

    @Test fun strictSingleHitWaitsEvenForShortAndCompoundQueueNumbers() {
        for (code in listOf("A1", "AB38", "38A")) {
            val task = original.copy(keyword = code)
            val once = SpeechEventTracker(waitForQueueFinal = { true }, strictQueue = { true })
            val partial = "请${code}号顾客"
            val match = requireNotNull(QueueNumberMatcher.match(partial, task))
            assertEquals(code, MatchLevel.HIGH_CONFIDENCE, match.level)
            once.offer(match, 16_000)
            assertTrue(code, once.pollInstantWake(16_000).isEmpty())
            assertTrue(code, once.advance(24_800, false).isEmpty())
            assertTrue(code, once.advance(58_000, false).isEmpty())
            once.reconcilePrimaryText(partial, true)
            assertSame(code, task, once.advance(59_000, true, true).single().match.task)
        }
    }

    @Test fun firstHitWaitsForACorrectionEvenWhenTheNumbersHaveDifferentDigits() {
        val once = SpeechEventTracker(waitForQueueFinal = { true }, strictQueue = { true })
        val corrected = other.copy(keyword = "B39")
        once.reconcileTasks(listOf(original, corrected))
        val partial = "请A38号顾客"
        once.noteVoiceActivity(16_000, true)
        once.offer(requireNotNull(QueueNumberMatcher.match(partial, original)), 16_000)
        assertTrue(once.pollInstantWake(16_000).isEmpty())
        assertTrue(once.advance(24_800, false).isEmpty())
        assertTrue(once.advance(58_000, false).isEmpty())
        val finalText = "请A38号顾客改为B39号取餐"
        once.reconcilePrimaryText(finalText, true)
        once.offer(requireNotNull(QueueNumberMatcher.match(finalText, corrected)), 59_000)
        val event = once.advance(59_000, true, true).single().match
        assertSame(corrected, event.task)
        assertEquals(MatchLevel.HIGH_CONFIDENCE, event.level)
        assertEquals(setOf(corrected.id), once.takeUtteranceNotificationTaskIds())
    }

    @Test fun cooldownUsesTheTriggerBeforeTheBoundaryEvenIfFinalComesAfterIt() {
        for (wake in listOf(false, true)) {
            val stream = SpeechEventTracker()
            assertTrue(stream.claimSupplementary(original, 16_000))
            stream.offer(requireNotNull(QueueNumberMatcher.match("请A38号顾客", original)), 111_999)
            if (wake) assertSame(original, stream.pollInstantWake(111_999).single().task)
            stream.reconcilePrimaryText("请38号顾客", true)
            assertTrue(stream.advance(112_001, false, true).isEmpty())
            assertEquals(if (wake) setOf(original.id) else emptySet<String>(), stream.takeUtteranceNotificationTaskIds())
            assertTrue(stream.claimSupplementary(original, 112_002))
        }
    }

    @Test fun aDowngradedFinalCannotRepeatASupplementaryReview() {
        assertTrue(tracker.claimSupplementary(original, 16_000))
        offer(original, 20_000)
        val revised = "请38号顾客"
        assertEquals(MatchLevel.FUZZY_SUSPECT, QueueNumberMatcher.match(revised, original)?.level)
        tracker.reconcilePrimaryText(revised, true)
        assertTrue(tracker.advance(24_000, false, true).isEmpty())
        assertTrue(tracker.claimSupplementary(original, 112_000))
        offer(original, 116_000)
        assertEquals(MatchLevel.HIGH_CONFIDENCE, tracker.advance(120_000, false, true).single().match.level)
    }

    @Test fun replacingOneNumberDoesNotInheritItsCooldownOrLiftAnotherNumbersCooldown() {
        offer(original, 16_000)
        offer(other, 16_000)
        assertEquals(2, tracker.advance(16_000, false, true).size)
        offer(edited, 20_000)
        offer(other, 20_000)
        assertSame(edited, tracker.advance(20_000, false, true).single().match.task)
    }

    @Test fun replacingANumberDoesNotInheritTheOldPendingRankOrTriggerTime() {
        offer(original, 16_000)
        offer(edited, 64_000, MatchLevel.FUZZY_SUSPECT)
        assertTrue(tracker.advance(64_000, true).isEmpty())
        val result = tracker.advance(66_000, false, true).single()
        assertSame(edited, result.match.task)
        assertEquals(MatchLevel.FUZZY_SUSPECT, result.match.level)
        assertEquals(64_000L - 42_400L, result.startSample)
    }

    @Test fun extendingTheSameNumberKeepsCooldownWhileChangingCategoryDoesNot() {
        offer(original, 16_000)
        tracker.advance(16_000, false, true)
        offer(original.copy(expiresAtMs = Long.MAX_VALUE), 20_000)
        assertTrue(tracker.advance(20_000, false, true).isEmpty())
        val gate = original.copy(category = TaskCategory.STATION_GATE)
        offer(gate, 24_000)
        assertSame(gate, tracker.advance(24_000, false, true).single().match.task)
    }

    @Test fun editWithoutANewMatchDropsTheOldPendingAndInstantWakeOnly() {
        offer(original, 16_000)
        offer(other, 16_000)
        assertEquals(2, tracker.pollInstantWake(16_000).size)
        tracker.reconcileTasks(listOf(edited, other))
        assertEquals(other.keyword, tracker.peekPendingKeyword())
        assertSame(other, tracker.advance(20_000, false, true).single().match.task)
        assertEquals(setOf(other.id), tracker.takeUtteranceNotificationTaskIds())
        assertTrue(tracker.claimSupplementary(edited, 20_000))
    }

    @Test fun supplementaryReviewSharesCooldownOnlyWithTheSameTarget() {
        offer(original, 16_000)
        assertFalse(tracker.claimSupplementary(original, 18_000))
        tracker.advance(20_000, false, true)
        assertFalse(tracker.claimSupplementary(original, 22_000))
        assertTrue(tracker.claimSupplementary(edited, 22_000))
        assertFalse(tracker.claimSupplementary(edited, 24_000))
        offer(edited, 26_000, MatchLevel.FUZZY_SUSPECT)
        assertTrue(tracker.advance(26_000, false, true).isEmpty())
        offer(original, 28_000, MatchLevel.FUZZY_SUSPECT)
        assertSame(original, tracker.advance(28_000, false, true).single().match.task)
    }
}
