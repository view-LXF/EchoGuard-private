package com.echoguard.app

import com.echoguard.app.core.domain.TaskCategory
import com.echoguard.app.core.domain.WatchTask
import com.echoguard.app.core.domain.applyTaskEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 监听词任务原地编辑与去重生命周期单元测试。
 */
class WatchTaskLifecycleTest {

    @Test fun aDraftOnlyRestartsTheClockAfterAnExplicitTimeEdit() {
        val source = WatchTask("one", "A38", TaskCategory.QUEUE_NUMBER, expiresAtMs = 240_000L)
        fun edit(time: Int?, keep: Boolean) = applyTaskEdit(listOf(source), source.id, "B24",
            if (time == null) TaskCategory.PERSONAL_NAME else source.category,
            time, nowMs = 180_001, keepDeadline = keep, expected = source).single()
        assertEquals(240_000L, edit(4, true).expiresAtMs)
        assertEquals(420_001L, edit(4, false).expiresAtMs)
        assertEquals(null, edit(null, true).expiresAtMs)
    }

    @Test fun staleDraftCannotOverwriteAnEditButAcceptsPauseOrCalibration() {
        val original = WatchTask("one", "A38", TaskCategory.QUEUE_NUMBER, expiresAtMs = 180_000L)
        fun save(tasks: List<WatchTask>) = applyTaskEdit(tasks, original.id, "B24", original.category,
            1, nowMs = 1000L, expected = original)
        listOf(original.copy(keyword = "A39"), original.copy(category = TaskCategory.CUSTOM),
            original.copy(expiresAtMs = 120_000L), original.copy(createdAtMs = original.createdAtMs + 1)
        ).forEach { changed ->
            val tasks = listOf(changed)
            assertSame(tasks, save(tasks))
        }
        val paused = save(listOf(original.copy(isActive = false, manualReviewOnly = true))).single()
        assertEquals("B24", paused.keyword)
        assertFalse(paused.isActive)
    }

    @Test fun formattingTheSameTicketPreservesManualReviewAndMergesAliases() {
        val a = WatchTask("a", "A38", TaskCategory.QUEUE_NUMBER, expiresAtMs = null,
            isActive = false, manualReviewOnly = true)
        val b = a.copy(id = "b", keyword = "B39", manualReviewOnly = false)
        for (source in listOf(a, b)) {
            val result = applyTaskEdit(listOf(a, b), source.id, "a-38号", a.category, 1, 0)
            val edited = result.single { it.id == "a" }
            assertTrue(edited.manualReviewOnly)
            assertFalse(edited.isActive)
            assertEquals(if (source === a) 2 else 1, result.size)
        }
    }

    @Test fun mergingPausedTasksDoesNotStartListening() {
        val keep = WatchTask("keep", "D27", TaskCategory.QUEUE_NUMBER, 0L, null)
        for (sourceOn in listOf(false, true)) for (targetOn in listOf(false, true)) {
            val source = keep.copy(id = "from", keyword = "B24", isActive = sourceOn)
            val target = keep.copy(id = "to", keyword = "A38", isActive = targetOn, manualReviewOnly = true)
            val result = applyTaskEdit(listOf(keep, source, target), "from", "a38", keep.category, 30, 1000L)
            assertSame(keep, result.first())
            assertEquals(listOf("keep", "to"), result.map { it.id })
            assertEquals(sourceOn || targetOn, result.last().isActive)
            assertTrue(result.last().manualReviewOnly)
        }
    }

    @Test fun anExpiredDuplicateCannotDonateItsIdentityOrCalibration() {
        val source = WatchTask("from", "B24", TaskCategory.QUEUE_NUMBER, 0L, null, isActive = false)
        val expired = source.copy(id = "old", keyword = "A38", expiresAtMs = 1000L, manualReviewOnly = true)
        val tasks = listOf(expired, source)
        val edited = applyTaskEdit(tasks, source.id, "A38", source.category, 30, 1000L).single()
        assertEquals(source.id, edited.id)
        assertFalse(edited.manualReviewOnly || edited.isActive)
        assertSame(tasks, applyTaskEdit(tasks, expired.id, "B24", source.category, 30, 1000L))
    }

    @Test
    fun editMiddleTaskKeywordPreservesOrderAndActiveFlagAndResetsManualReview() {
        val now = 1_000_000L
        val tasks = listOf(
            WatchTask(id = "t1", keyword = "A10", category = TaskCategory.QUEUE_NUMBER, createdAtMs = now),
            WatchTask(
                id = "t2",
                keyword = "A38",
                category = TaskCategory.QUEUE_NUMBER,
                createdAtMs = now,
                isActive = false,
                highConfidenceThreshold = 0.96f,
                manualReviewOnly = true
            ),
            WatchTask(id = "t3", keyword = "南京南站", category = TaskCategory.STATION_GATE, createdAtMs = now)
        )

        val edited = applyTaskEdit(
            tasks = tasks,
            taskId = "t2",
            newKeyword = "B12",
            newCategory = TaskCategory.QUEUE_NUMBER,
            ttlMinutes = 45,
            nowMs = now
        )

        assertEquals(listOf("t1", "t2", "t3"), edited.map { it.id })
        val updated = edited[1]
        assertEquals("B12", updated.keyword)
        assertFalse(updated.isActive)
        assertEquals(0.90f, updated.highConfidenceThreshold, 0.0001f)
        assertFalse(updated.manualReviewOnly)
        assertEquals(now + 45 * 60_000L, updated.expiresAtMs)
    }

    @Test
    fun editOnlyTtlWithSameKeywordPreservesCalibrationThresholds() {
        val now = 2_000_000L
        val tasks = listOf(
            WatchTask(
                id = "t1",
                keyword = "12B",
                category = TaskCategory.STATION_GATE,
                createdAtMs = now,
                highConfidenceThreshold = 0.95f,
                manualReviewOnly = true
            )
        )

        val edited = applyTaskEdit(
            tasks = tasks,
            taskId = "t1",
            newKeyword = "12b",
            newCategory = TaskCategory.STATION_GATE,
            ttlMinutes = 90,
            nowMs = now
        )

        assertEquals(1, edited.size)
        assertEquals(0.95f, edited[0].highConfidenceThreshold, 0.0001f)
        assertTrue(edited[0].manualReviewOnly)
        assertEquals(now + 90 * 60_000L, edited[0].expiresAtMs)
    }

    @Test
    fun removedTaskEditCannotActivateAnotherTask() {
        val now = 3_000_000L
        val tasks = listOf(
            WatchTask("t1", "A38", TaskCategory.QUEUE_NUMBER, createdAtMs = now, expiresAtMs = null, isActive = false)
        )

        val edited = applyTaskEdit(tasks, "removed", "a38", TaskCategory.CUSTOM, 30, now)

        assertSame(tasks, edited)
    }

    @Test
    fun taskExpiringAtEditTimeCannotMergeOrBeRenewed() {
        val now = 3_000_000L
        val tasks = listOf(
            WatchTask("t1", "A38", TaskCategory.QUEUE_NUMBER, createdAtMs = now, expiresAtMs = null, isActive = false),
            WatchTask("t2", "B24", TaskCategory.QUEUE_NUMBER, createdAtMs = now - 60_000, expiresAtMs = now)
        )

        assertSame(tasks, applyTaskEdit(tasks, "t2", "a38", TaskCategory.CUSTOM, 30, now))
        assertSame(tasks, applyTaskEdit(tasks, "t2", "B24", TaskCategory.QUEUE_NUMBER, 30, now))
    }

    @Test
    fun editKeywordToExistingOtherTaskDeduplicatesAndActivatesTarget() {
        val now = 3_000_000L
        val tasks = listOf(
            WatchTask(id = "t1", keyword = "A38", category = TaskCategory.QUEUE_NUMBER, isActive = false, createdAtMs = now),
            WatchTask(id = "t2", keyword = "B24", category = TaskCategory.QUEUE_NUMBER, createdAtMs = now, expiresAtMs = now + 1)
        )

        val edited = applyTaskEdit(
            tasks = tasks,
            taskId = "t2",
            newKeyword = "a38",
            newCategory = TaskCategory.QUEUE_NUMBER,
            ttlMinutes = 30,
            nowMs = now
        )

        assertEquals(1, edited.size)
        assertEquals("t1", edited[0].id)
        assertEquals("a38", edited[0].keyword)
        assertTrue(edited[0].isActive)
        assertEquals(now + 30 * 60_000L, edited[0].expiresAtMs)
    }
}
