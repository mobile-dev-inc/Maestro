package maestro.test

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import maestro.Maestro
import maestro.ScreenRecording
import maestro.orchestra.ArtifactKind
import maestro.orchestra.Orchestra
import maestro.test.drivers.FakeDriver
import okio.Buffer
import okio.Sink
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant

/**
 * Tests that only check recording startup leave the recording open because close() pads
 * to a 3s minimum duration and the FakeDriver has nothing to release.
 */
class ScreenRecordingStartedAtTest {

    @Test
    fun `a recording reports the start the driver observed, as is`() {
        val driverStartedAt = Instant.ofEpochMilli(1_700_000_000_000L)
        val driver = object : FakeDriver() {
            override fun startScreenRecording(out: Sink): ScreenRecording {
                val inner = super.startScreenRecording(out)
                return object : ScreenRecording by inner {
                    override val startedAt: Instant = driverStartedAt
                }
            }
        }.also { it.open() }

        Maestro(driver).use { maestro ->
            val recording = runBlocking { maestro.startScreenRecording(Buffer()) }

            assertThat(recording!!.startedAt).isEqualTo(driverStartedAt)
        }
    }

    @Test
    fun `a second startScreenRecording while one is running starts nothing and returns null`() {
        val driver = FakeDriver().also { it.open() }
        Maestro(driver).use { maestro ->
            runBlocking { maestro.startScreenRecording(Buffer()) }
            val second = runBlocking { maestro.startScreenRecording(Buffer()) }

            assertThat(second).isNull()
        }
    }

    @Test
    fun `interrupting the minimum duration wait stops the recording once and allows another start`() {
        val driver = FakeDriver().also { it.open() }
        Maestro(driver).use { maestro ->
            val recording = runBlocking { maestro.startScreenRecording(Buffer()) }!!

            assertThrows<InterruptedException> {
                Thread.currentThread().interrupt()
                recording.close()
            }

            driver.assertEventCount(FakeDriver.Event.StopRecording, 1)
            assertThat(runBlocking { maestro.startScreenRecording(Buffer()) }).isNotNull()
        }
    }

    @Test
    fun `a driver failure to stop leaves the next recording free to start`() {
        val driver = object : FakeDriver() {
            override fun startScreenRecording(out: Sink): ScreenRecording {
                val inner = super.startScreenRecording(out)
                return object : ScreenRecording by inner {
                    override fun close() = throw IllegalStateException("recorder pull failed")
                }
            }
        }.also { it.open() }

        Maestro(driver).use { maestro ->
            val first = runBlocking { maestro.startScreenRecording(Buffer()) }
            assertThrows<IllegalStateException> { first!!.close() }

            val second = runBlocking { maestro.startScreenRecording(Buffer()) }

            assertThat(second).isNotNull()
        }
    }

    @Test
    fun `cancellation before the driver returns closes the recording and allows another start`() {
        val firstStart = Job()
        val driver = object : FakeDriver() {
            override fun startScreenRecording(out: Sink): ScreenRecording =
                super.startScreenRecording(out).also { firstStart.cancel() }
        }.also { it.open() }

        Maestro(driver).use { maestro ->
            assertThrows<CancellationException> {
                runBlocking(firstStart) { maestro.startScreenRecording(Buffer()) }
            }

            driver.assertEventCount(FakeDriver.Event.StopRecording, 1)
            assertThat(runBlocking { maestro.startScreenRecording(Buffer()) }).isNotNull()
        }
    }

    @Test
    fun `an unimplemented full-run recording leaves no artifact and allows another start`(@TempDir artifactsDir: Path) {
        var supported = false
        val driver = object : FakeDriver() {
            override fun startScreenRecording(out: Sink): ScreenRecording {
                if (!supported) throw NotImplementedError()
                return super.startScreenRecording(out)
            }
        }.also { it.open() }

        Maestro(driver).use { maestro ->
            val orchestra = Orchestra(maestro, artifactsDir = artifactsDir, captureFullArtifacts = true)
            val result = runBlocking { orchestra.runFlow(emptyList()) }

            assertThat(artifactsDir.resolve("screen-recording.mp4").toFile().exists()).isFalse()
            assertThat(result.artifactManifest.entries.none { it.kind == ArtifactKind.SCREEN_RECORDING }).isTrue()
            supported = true
            assertThat(runBlocking { maestro.startScreenRecording(Buffer()) }).isNotNull()
        }
    }

    @Test
    fun `a driver failure to start leaves the next recording free to start`() {
        var fail = true
        val driver = object : FakeDriver() {
            override fun startScreenRecording(out: Sink): ScreenRecording {
                if (fail) throw IllegalStateException("emulator cannot record")
                return super.startScreenRecording(out)
            }
        }.also { it.open() }

        Maestro(driver).use { maestro ->
            assertThrows<IllegalStateException> { runBlocking { maestro.startScreenRecording(Buffer()) } }
            fail = false

            val recording = runBlocking { maestro.startScreenRecording(Buffer()) }

            assertThat(recording).isNotNull() // a real recording, not the null of an in-progress one
        }
    }
}
