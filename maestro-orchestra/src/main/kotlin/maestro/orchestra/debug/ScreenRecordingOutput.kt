package maestro.orchestra.debug

import maestro.Maestro
import maestro.ScreenRecording
import okio.Sink
import java.io.File
import java.time.Instant

/**
 * Starts a screen recording that writes into [file] through [sink].
 *
 * When no recording starts, [sink] is closed and [file] deleted, so no empty recording is left
 * on disk or reported as an artifact. That covers both outcomes: a recording already in
 * progress (returns null) and a driver that failed to start (the failure is rethrown).
 */
internal suspend fun Maestro.startScreenRecordingInto(sink: Sink, file: File): ScreenRecording? {
    val recording = try {
        startScreenRecording(sink)
    } catch (e: Throwable) {
        discardRecordingOutput(sink, file)
        throw e
    }
    if (recording == null) {
        discardRecordingOutput(sink, file)
        return null
    }
    return object : ScreenRecording {
        override val startedAt: Instant get() = recording.startedAt

        override fun close() {
            try {
                sink.use { recording.close() }
            } finally {
                // The collector drops records whose file is gone, keeping 0-byte recordings out of the manifest.
                if (file.length() == 0L) file.delete()
            }
        }
    }
}

private fun discardRecordingOutput(sink: Sink, file: File) {
    // A failed close must not mask why the recording did not start.
    runCatching { sink.close() }
    file.delete()
}
