package maestro.cli.analytics

import maestro.cli.command.PrintHierarchyCommand
import maestro.cli.command.RecordCommand
import maestro.cli.command.ReportFormat
import maestro.cli.command.TestCommand
import maestro.utils.isSingleFile
import java.util.concurrent.TimeUnit

/**
 * What is reported of a command that an engine runs: that it started, and once the engine has exited, how
 * long it took and whether it succeeded.
 *
 * An engine reports nothing about what it runs. The client sees a run from outside, so these events are about
 * the whole command, from starting the engine to its exit, and say of the outcome what the exit code says.
 * What only the engine could tell is not in them: how many flows ran on how many devices, why a run failed.
 *
 * Nor do they name the platform of the device. Every event carries a `platform` already, the operating system
 * maestro runs on (see [SuperProperties]), and an event's own property of that name never got past it.
 */
internal class RunReport(
    val started: PostHogEvent,
    val finished: (status: RunStatus, durationMs: Long) -> PostHogEvent,
) {

    /** Reports the run that [run] makes, and returns the exit code [run] ended with. */
    fun around(run: () -> Int): Int {
        Analytics.trackEvent(started)
        val startedAt = System.nanoTime()
        val exitCode = run()
        val durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
        Analytics.trackEvent(finished(if (exitCode == 0) RunStatus.SUCCESS else RunStatus.ERROR, durationMs))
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

        /**
         * Whether the engine runs what was asked for as one flow, rather than as a suite: one file, no report,
         * and not the same file on every shard.
         */
        private fun TestCommand.runsOneFlow(): Boolean =
            flowFiles.isSingleFile && format == ReportFormat.NOOP && (shardAll ?: 1) <= 1
    }
}
