package com.jsoizo.mutation

import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Only a mutant that was reached can cause an endless run, and starting Gradle can take much longer than usual. */
internal data class TimeLimit(val secondsToReachMutant: Int, val secondsAfterwards: Int)

internal class GradleDeadline(private val limit: TimeLimit, private val hits: Path, private val activeId: Int) {
    /** Calls [isFinished], which waits for the given time, until it returns `true` or the time is over. */
    fun await(isFinished: (Duration) -> Boolean): GradleRun.TimedOut? {
        val hit = hits.resolve("$activeId")
        val start = TimeSource.Monotonic.markNow()
        var reached: TimeSource.Monotonic.ValueTimeMark? = null
        while (!isFinished(100.milliseconds)) {
            if (reached == null && Files.exists(hit)) reached = TimeSource.Monotonic.markNow()
            val seconds = if (reached == null) limit.secondsToReachMutant else limit.secondsAfterwards
            if ((reached ?: start).elapsedNow() > seconds.seconds) {
                return GradleRun.TimedOut(seconds, if (reached == null) emptySet() else setOf(activeId))
            }
        }
        return null
    }
}
