package com.echoguard.app

import com.echoguard.app.core.domain.*
import org.junit.Assert.*
import org.junit.Test

class QueueConflictTest {
    private fun task(code: String) =
        WatchTask(code, code, TaskCategory.QUEUE_NUMBER, createdAtMs = 0, expiresAtMs = null)

    private fun direct(code: String, text: String) =
        QueueNumberMatcher.match(text, task(code))?.let(QueueDelivery::primary)?.level

    @Test fun removingCompetitorCannotFinalizeAnOldPartial() {
        val bare = task("38")
        val letter = task("A38")
        for (strict in listOf(true, false)) {
            val tracker = SpeechEventTracker(strictQueue = { strict })
            tracker.reconcileTasks(listOf(bare, letter))
            val partial = QueueNumberMatcher.match("请38号顾客取餐", bare)!!
            tracker.offer(partial, 16000)
            tracker.reconcileTasks(listOf(bare))
            assertEquals(!strict, tracker.pollInstantWake(16000).isNotEmpty())
            assertEquals(!strict, tracker.advance(25600, false).isNotEmpty())
            tracker.reconcilePrimaryText("请A38号顾客取餐", true)
            assertTrue(tracker.advance(27000, false, true).isEmpty())
            tracker.reset()
            tracker.reconcileTasks(listOf(bare, task("A038")))
            tracker.offer(partial, 28000)
            assertEquals(listOf("38"), tracker.pollInstantWake(28000).map { it.task.keyword })
            tracker.reconcileTasks(listOf(letter))
            assertTrue(tracker.advance(30000, false, true).isEmpty())
        }
    }

    @Test fun startingANewUtteranceDoesNotForgetOtherTicketsCooldown() {
        val other = task("B42")
        val tracker = SpeechEventTracker(strictQueue = { true })
        val call = QueueNumberMatcher.match("请B42号顾客取餐", other)!!
        tracker.offer(call, 16000)
        assertEquals(1, tracker.advance(16000, false, true).size)
        tracker.resetUtterance()
        tracker.reconcileTasks(listOf(other, task("A38")))
        tracker.offer(call, 24000)
        assertTrue(tracker.advance(24000, false, true).isEmpty())
        tracker.reset()
        tracker.offer(call, 25000)
        assertEquals(1, tracker.advance(25000, false, true).size)
    }

    @Test fun anExplicitFlightNumberDoesNotRequireACustomerSuffix() {
        for (text in listOf("乘坐爱慕油五一零一次航班的旅客请登机", "乘坐MU5101次航班的旅客请登机",
            "乘坐CA1234次航班的旅客请登机")) {
            val target = if ("CA" in text) "CA1234" else "MU5101"
            val observation = QueueObservation(text, "", "", "", emptyList(), emptyList(), "", "")
            for (live in listOf(false, true)) {
                assertEquals(text, QueueVerdict(QueueDecision.AUTO, "main", false),
                    QueueComparison.decide(observation, target, strict = true, protectBare = live))
            }
        }
    }

    @Test fun shortAndCompoundTicketsObeyFinalCorrectionsAndNeverNameAWindow() {
        for (code in listOf("A1", "AB38", "38A")) {
            val old = "请${code}号顾客，改为B39号取餐"
            val next = "请B39号顾客，改为${code}号取餐"
            assertNull(old, direct(code, old))
            assertEquals(old, MatchLevel.HIGH_CONFIDENCE, direct("B39", old))
            assertNull(next, direct("B39", next))
            assertEquals(next, MatchLevel.HIGH_CONFIDENCE, direct(code, next))
            assertNull(code, direct(code, "请到${code}号窗口"))
        }
    }

    @Test fun aCompletedServiceCorrectionWithdrawsOnlyTheSupersededCustomer() {
        for ((text, expected) in listOf(
            "请A38号顾客改为B38号去窗口办理" to "B38",
            "请A38号顾客改为B38号前往柜台" to "B38",
            "请A38号顾客改为B38号窗口办理" to "A38",
            "请A38号顾客取餐，更正为B38号顾客" to "B38",
            "请A38号取餐，改为B38号顾客" to "B38",
            "请A38号顾客，改为B38号取餐" to "B38",
            "请38号顾客，改为A38号顾客，再改为B38号顾客" to "B38",
            "38号顾客改为A38顾客" to "A38",
            "请A38号顾客，更正为B38号取餐窗口" to "A38",
            "请A38号顾客，更正为B38号取餐服务窗口" to "A38",
            "请A38号顾客，改为B3" to "A38"
        )) {
            assertEquals(text, listOf(expected), listOf("38", "A38", "B38").filter { direct(it, text) != null })
            assertEquals(text, MatchLevel.HIGH_CONFIDENCE, direct(expected, text))
        }
        val changed = "请A38号顾客改为B39号去窗口办理"
        assertNull(direct("A38", changed))
        assertEquals(MatchLevel.HIGH_CONFIDENCE, direct("B39", changed))
        for (code in listOf("A38", "B38"))
            assertEquals(MatchLevel.HIGH_CONFIDENCE, direct(code, "请A38号顾客，另请B38号顾客"))
    }

    @Test fun affirmativeCallIsNotADirectionOrANegatedAnnouncement() {
        for (text in listOf("叫到38号顾客取餐", "现在叫到三十八号顾客", "叫 到 38 号顾客取餐")) {
            assertEquals(text, MatchLevel.HIGH_CONFIDENCE, direct("38", text))
            assertNull(text, DialectReviewPolicy.choose(text, "请A38号顾客", listOf(task("A38")), 0, strictQueue = true))
        }
        for (text in listOf("请到38号取餐", "叫到38号窗口", "还没叫到38号顾客", "尚未叫到38号顾客"))
            assertNull(text, direct("38", text))
        assertNull(direct("A38", "请到A38号顾客服务窗口领取"))
        assertNull(direct("A38", "叫到A38号取餐窗口"))
        assertEquals(MatchLevel.HIGH_CONFIDENCE, direct("A38", "请A38号顾客到窗口取餐"))
    }

    @Test fun spokenCorrectionsPunctuationAndChains() {
        for ((text, expected) in listOf(
            "请A38号顾客，更正为比三十八号顾客" to "B38",
            "请A38号顾客，改为，038号顾客" to "038",
            "请38号顾客，改为A38号，改为B38号顾客" to "B38",
            "请38号顾客，改为A38号窗口取餐" to "38",
            "请38号顾客，更正为A3" to "38"
        )) {
            val heard = listOf("38", "038", "A38", "B38").filter { direct(it, text) != null }
            assertEquals(text, listOf(expected), heard)
            assertEquals(text, MatchLevel.HIGH_CONFIDENCE, direct(expected, text))
        }
    }

    @Test fun eitherAlternativeCanWithdrawOrPointToAWindow() {
        val clear = "请A38号顾客取餐"
        fun decide(a: String, b: String) = QueueComparison.decide(
            QueueObservation("", "", "", "", listOf(a), listOf(b), "", ""), "A38", true
        ).decision
        for (invalid in listOf("请A38号顾客，更正为B38号顾客", "请到A38号窗口", "请A38号取餐窗口")) {
            assertEquals(invalid, QueueDecision.MISS, decide(clear, invalid))
            assertEquals(invalid, QueueDecision.MISS, decide(invalid, clear))
        }
        assertEquals(QueueDecision.REVIEW, decide(clear, clear))
    }

    @Test fun conflictingViewsOnlyVetoWithAClearCallBoundary() {
        val recorded = QueueObservation("哎三号可到报告烫头发", "敬I七五三号顾客道三号窗口头滩",
            "敬爱七五三号顾客道三号窗口口产", "报告报告上", emptyList(), emptyList(), "", "号顾客到叫号窗口")
        val verdict = QueueComparison.decide(recorded, "A753", true)
        assertEquals(QueueVerdict(QueueDecision.REVIEW, "queue_retry", true), verdict)
        for (clear in listOf("请I七五三号顾客", "下一位是Ｉ７５３顾客", "I753号顾客", "请I753顾客")) {
            assertEquals(clear, QueueDecision.MISS,
                QueueComparison.decide(recorded.copy(dialect = clear), "A753", true).decision)
        }
        assertEquals(QueueDecision.MISS, QueueComparison.decide(recorded, "753", true).decision)
    }

    @Test fun normalizedOtherCustomerCanOnlyVeto() {
        val target = task("A38")
        val clear = "请A38号顾客"
        fun review(primary: String, secondary: String = clear) =
            DialectReviewPolicy.choose(primary, secondary, listOf(target), 0, strictQueue = true)
        for (text in listOf("请Ｂ３８ 号顾客", "请Ｂ·三十八号顾客", "请B38顾客，另请Ａ３８患者")) {
            assertNull(text, review(text))
        }
        assertNull(review("听不清", "请B38顾客到A38号"))
        assertNotNull(review("请B38顾客，另请A38患者"))
        assertNotNull(review("请B38顾客和A38顾客取餐"))
    }

    @Test fun competingTasksWaitForTheCorrectedFinal() {
        for ((first, last) in listOf("38" to "A38", "A38" to "38", "A38" to "B38")) {
            val tasks = listOf(task(first), task(last))
            val tracker = SpeechEventTracker(strictQueue = { true })
            tracker.reconcileTasks(tasks)
            fun feed(code: String, sample: Long, final: Boolean) {
                val text = "请${code}号顾客取餐"
                tracker.reconcilePrimaryText(text, final)
                for (task in tasks) QueueNumberMatcher.match(text, task)?.let { tracker.offer(it, sample) }
                assertTrue("$first -> $last early $code", tracker.pollInstantWake(sample).isEmpty())
            }
            feed(first, 16000, false)
            assertTrue(tracker.advance(25600, false).isEmpty())
            assertTrue(tracker.advance(60000, false).isEmpty())
            feed(last, 64000, true)
            assertEquals(listOf(last), tracker.advance(64000, false, true).map { it.match.task.keyword })
        }
    }

    @Test fun twoSeparateCallsStillReachBothTickets() {
        val tasks = listOf(task("38"), task("A38"))
        val text = "请A38号顾客取餐，另请38号顾客取餐"
        val tracker = SpeechEventTracker(strictQueue = { true })
        tracker.reconcileTasks(tasks)
        for (task in tasks) QueueNumberMatcher.match(text, task)?.let { tracker.offer(it, 16000) }
        assertEquals(setOf("A38", "38"), tracker.advance(16500, false, true).map { it.match.task.keyword }.toSet())
    }

    @Test fun correctedIdentifierCannotTriggerTheWithdrawnTicket() {
        val text = "请38号顾客，更正为A38号顾客取餐"
        assertNull(direct("38", text))
        assertEquals(MatchLevel.HIGH_CONFIDENCE, direct("A38", text))
        assertNull(direct("38", "38号顾客，更正为Ａ 38号"))
        assertEquals(MatchLevel.HIGH_CONFIDENCE, direct("38", "请38号顾客，改为A38号窗口取餐"))
    }

    @Test fun recallDoesNotLoseAnExplicitLetter() {
        for (text in listOf("请Ａ38号顾客", "请A·38号顾客", "请a — 38号顾客")) {
            assertFalse(text, "38" in QueueClues.extract(text))
        }
        assertEquals(listOf("38"), QueueClues.extract("请38号顾客到A38号窗口"))
    }

    @Test fun otherCustomersWithoutHaoCannotLicenseAReview() {
        for (primary in listOf("请B38顾客取餐", "请A038顾客取餐", "请B38顾客和C38顾客取餐")) {
            val views = QueueObservation(primary, "请A38号顾客取餐", "", "", emptyList(), emptyList(), "", "")
            assertEquals(primary, QueueDecision.MISS, QueueComparison.decide(views, "A38", true).decision)
        }
    }
}
