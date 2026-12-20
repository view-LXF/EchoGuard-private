package com.echoguard.app

import com.echoguard.app.core.domain.*
import com.echoguard.app.state.restoredTasks
import org.junit.Assert.*
import org.junit.Test

class AlertResolutionTest {
    private val target = WatchTask("q", "D29", TaskCategory.QUEUE_NUMBER, 0L, 6000L)
    private val unrelated = WatchTask("s", "南站", TaskCategory.STATION_GATE, 1L, null)
    private val tasks = listOf(unrelated, target)
    private val event = AlertEvent("e", "听到目标", target.id, target.keyword, "请 D29 号取餐",
        .72f, MatchLevel.FUZZY_SUSPECT, timestampMs = 500L, detectedTask = target)

    @Test fun deferredDeliveryRechecksSourceModeAndCategory() {
        val high = event.copy(level = MatchLevel.HIGH_CONFIDENCE)
        for (mode in listOf(MonitoringMode.CONTINUOUS, MonitoringMode.FIRST_HIT, MonitoringMode.TIMED)) {
            assertTrue(high.mayDeliver(tasks, 5999, true, mode) { true })
            assertFalse(high.mayDeliver(tasks, 6000, true, mode) { true })
            assertFalse(high.mayDeliver(tasks, 500, false, mode) { true })
            assertFalse(high.mayDeliver(tasks, 500, true, mode) { false })
            for (next in listOf(target.copy(), target.copy(keyword = "D30"), target.copy(isActive = false))) {
                assertFalse(high.hasLiveSource(listOf(unrelated, next), 1000))
                assertFalse(high.mayDeliver(listOf(unrelated, next), 1000, true, mode) { true })
            }
        }
        val manual = target.copy(manualReviewOnly = true)
        assertFalse(high.copy(detectedTask = manual).mayDeliver(listOf(manual), 1000, true,
            MonitoringMode.CONTINUOUS) { true })
        assertTrue(event.copy(detectedTask = manual).mayDeliver(listOf(manual), 1000, true,
            MonitoringMode.QUIET_WAIT) { true })
        assertFalse(high.mayDeliver(tasks, 1000, true, MonitoringMode.QUIET_WAIT) { true })
        assertTrue(high.copy(silentByChoice = true).mayDeliver(tasks, 1000, true, MonitoringMode.QUIET_WAIT) { true })
        assertTrue(high.copy(level = MatchLevel.HAZARD_SIREN).hasLiveSource(emptyList(), 7000))
        assertTrue(high.copy(provenance = DataProvenance.DEMO_SIMULATION).hasLiveSource(emptyList(), 7000))
    }

    @Test fun disablingAWatchCategoryRevokesOnlyItsLiveActions() {
        fun permits(category: TaskCategory) = category != TaskCategory.QUEUE_NUMBER
        assertFalse(event.hasLiveSource(tasks, 1000, ::permits))
        assertSame(target, event.currentTask(tasks, 1000))
        val station = event.copy(detectedTask = unrelated, matchedTaskId = unrelated.id, keyword = unrelated.keyword)
        assertTrue(station.hasLiveSource(tasks, 1000, ::permits))
        assertTrue(event.copy(level = MatchLevel.HAZARD_SIREN).hasLiveSource(tasks, 1000, ::permits))
    }

    @Test fun notificationDeadlineDoesNotDisableHistory() {
        var elapsed = 10L
        val window = NotificationActions { elapsed }
        window.open("first")
        elapsed += 14999L
        assertTrue(window.valid("first"))
        window.open("second")
        elapsed++
        assertFalse(window.valid("first"))
        assertTrue(window.valid("second"))
        assertNotNull(event.resolve(AlertAction.COMPLETE, tasks, 5999))
        window.revoke("second")
        assertFalse(window.valid("second"))
        window.open("third")
        elapsed -= 1
        assertFalse(window.valid("third"))
        window.open("fourth")
        window.clear()
        assertFalse(window.valid("fourth"))
        assertFalse(window.valid("unknown"))
    }

    @Test fun staleIdsCannotAlterEditedOrReusedTasks() {
        listOf(target.copy(keyword = "D30"), target.copy(createdAtMs = 1000),
            target.copy(category = TaskCategory.CUSTOM), target.copy(expiresAtMs = 6001),
            target.copy(isActive = false), target.copy(), target.copy(isActive = false).copy(isActive = true)
        ).forEach { changed ->
            AlertAction.entries.forEach { action ->
                assertNull(event.resolve(action, listOf(changed, unrelated), 1001))
            }
        }
        assertNull(event.currentTask(listOf(unrelated), 1001))
        assertNull(event.currentTask(listOf(target, target), 1001))
        assertNull(event.currentTask(tasks, 6000))
        assertNull(event.copy(keyword = "D30").currentTask(tasks, 1001))
    }

    @Test fun simulationsAndHazardsCannotChangeUserTasks() {
        listOf(event.copy(provenance = DataProvenance.DEMO_SIMULATION),
            event.copy(provenance = DataProvenance.MANUAL_SIMULATION),
            event.copy(level = MatchLevel.HAZARD_SIREN), event.copy(detectedTask = null),
            event.copy(matchedTaskId = "s")
        ).forEach { sample ->
            AlertAction.entries.forEach { assertNull(sample.resolve(it, tasks, 2000)) }
        }
    }

    @Test fun accurateFeedbackUsesTaskThresholdAndIsIdempotent() {
        val accepted = event.resolve(AlertAction.CONFIRM, tasks, 1000)!!
        assertSame(tasks, accepted.tasks)
        assertEquals(.9f, accepted.record!!.thresholdBefore, .0001f)
        assertEquals(.9f, accepted.record!!.thresholdAfter, .0001f)
        assertNull(accepted.event.resolve(AlertAction.CONFIRM, tasks, 1100))
        assertNull(accepted.event.resolve(AlertAction.FALSE_ALARM, tasks, 1100))
        assertSame(target, accepted.event.resolve(AlertAction.COMPLETE, tasks, 1100)!!.completed)
    }

    @Test fun wrongFeedbackAdjustsOnlyItsSourceAndInvalidatesOlderAlerts() {
        val adjusted = event.resolve(AlertAction.FALSE_ALARM, tasks, 1800)!!
        assertSame(unrelated, adjusted.tasks.first())
        assertTrue(adjusted.tasks.last().manualReviewOnly)
        assertEquals(.95f, adjusted.tasks.last().highConfidenceThreshold, .0001f)
        assertEquals(1800L, adjusted.record!!.timestampMs)
        assertNull(event.resolve(AlertAction.FALSE_ALARM, adjusted.tasks, 1801))
        assertNull(adjusted.event.resolve(AlertAction.FALSE_ALARM, tasks, 1801))
        assertNull(event.copy(id = "old").resolve(AlertAction.COMPLETE, adjusted.tasks, 1801))
    }

    @Test fun expiredDuplicatesCannotBlockUndoDuringTheCleanupInterval() {
        val expired = target.copy(id = "old", expiresAtMs = 1000L)
        val restored = restoredTasks(listOf(unrelated, expired), listOf(target), 1000L)
        assertEquals(listOf(target, unrelated), restored)
        assertNotSame(target, restored.first())
    }

    @Test fun completionAndUndoNeverResurrectOldNotificationActions() {
        val done = event.resolve(AlertAction.COMPLETE, tasks, 1200)!!
        assertSame(target, done.completed)
        assertEquals(listOf(unrelated), done.tasks)
        assertNull(done.record)
        assertNull(done.event.resolve(AlertAction.COMPLETE, tasks, 2000))
        val restored = restoredTasks(done.tasks, listOf(target), 2000)
        assertEquals(target, restored.first())
        assertNull(event.resolve(AlertAction.COMPLETE, restored, 2001))
        assertSame(unrelated, restored.last())
    }

    @Test fun onlyQueuesAndStationTasksHaveCompletionActions() {
        for (category in TaskCategory.entries) {
            val task = target.copy(category = category)
            val done = event.copy(detectedTask = task).resolve(AlertAction.COMPLETE, listOf(task), 1200)
            assertEquals(category == TaskCategory.QUEUE_NUMBER || category == TaskCategory.STATION_GATE, done != null)
        }
    }
}
