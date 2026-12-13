package maestro.cli.analytics

import maestro.cli.command.PrintHierarchyCommand
import maestro.cli.command.RecordCommand
import maestro.cli.command.TestCommand
import java.util.concurrent.TimeUnit

/**
 * What is reported of a command that runs something on devices: that it started, and once it has ended, how
 * long it took and whether it succeeded.
 *
 * An engine reports nothing about what it runs. These events are about the whole command, from its start to
 * its end, and say of the outcome what the exit code says, whether the engine ran the command whole or the
 * client ran it through the engine's API. They do not say how many flows ran on how many devices, nor why a
 * run failed.
 *
 * Nor do they name the platform of the device. Every event carries a `platform` already, the operating system
 * maestro runs on (see [SuperProperties]), and an event's own property of that name never got past it.
 */
internal class RunReport(
    val started: PostHogEvent,
    val finished: (status: RunStatus, durationMs: Long) -> PostHogEvent,
) {

    /** Reports the run that [run] makes, and returns the exit code [run] ended with. A run that throws has failed. */
    fun around(run: () -> Int): Int {
        Analytics.trackEvent(started)
        val startedAt = System.nanoTime()
        fun ended(status: RunStatus) {
            val durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            Analytics.trackEvent(finished(status, durationMs))
        }
        val exitCode = try {
            run()
        } catch (e: Throwable) {
            ended(RunStatus.ERROR)
            throw e
        }
        ended(if (exitCode == 0) RunStatus.SUCCESS else RunStatus.ERROR)
        return exitCode
    }

    companion object {

        /** The report of a run of [command], or null when runs of it are not reported. */
        fun of(command: Any): RunReport? = when (command) {
            is TestCommand ->
                if (command.runsOneFlow()) {
                    RunReport(TestRunStartedEvent()) { status, durationMs ->
                        TestRunFinishedEvent(status = status, durationMs = durationMs)
                    }
                } else {
                    RunReport(WorkspaceRunStartedEvent()) { status, durationMs ->
                        WorkspaceRunFinishedEvent(status = status, durationMs = durationMs)
                    }
                }
            is RecordCommand ->
                RunReport(RecordStartedEvent()) { status, durationMs ->
                    RecordFinishedEvent(status = status, durationMs = durationMs)
                }
            is PrintHierarchyCommand ->
                RunReport(PrintHierarchyStartedEvent()) { status, durationMs ->
                    PrintHierarchyFinishedEvent(success = status == RunStatus.SUCCESS, durationMs = durationMs)
                }
            else -> null
        }
    }
}
