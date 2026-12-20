package com.echoguard.app

import com.echoguard.app.core.domain.*

/** Exercise the production main decision for the exact same TSV rows as the C# reader. */
object TicketMatrix {
    @JvmStatic
    fun main(args: Array<String>) {
        val output = System.out.bufferedWriter(Charsets.UTF_8)
        System.`in`.bufferedReader(Charsets.UTF_8).forEachLine { line ->
            val (text, target) = line.split('\t')
            val task = WatchTask(target, target, TaskCategory.QUEUE_NUMBER, createdAtMs = 0, expiresAtMs = null)
            val result = QueueNumberMatcher.match(text, task)?.let(QueueDelivery::primary)
            output.write(when (result?.level) {
                null -> "MISS"
                MatchLevel.HIGH_CONFIDENCE -> "AUTO"
                MatchLevel.FUZZY_SUSPECT -> "REVIEW"
                else -> error("Unexpected level")
            })
            output.newLine()
        }
        output.flush()
    }
}
