package util

import com.google.common.truth.Truth.assertThat
import device.SimctlIOSDevice
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.spyk
import io.mockk.verify
import maestro.utils.TempFileHandler
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import xcuitest.installer.Context
import xcuitest.installer.LocalXCTestInstaller
import java.io.File
import java.util.stream.Stream

class ScreenRecordingTest {
    private val files = TempFileHandler()
    private val simulator = SimctlIOSDevice("device", files)
    private val single = """{"result":{"displays":[{"type":{"integrated":{}}}]}}"""
    private val outer = displays(outerActive = true, innerActive = false)
    private val inner = displays(outerActive = false, innerActive = true)
    private val sample = checkNotNull(javaClass.getResource("/mp4/short_media.mov")).readBytes()
    private val selectedDisplays = mutableListOf<String?>()
    private val recorder = mockk<Process>(relaxed = true) {
        every { waitFor(any(), any()) } returns true
        every { inputStream } answers { "RECORDING_STARTED\n".byteInputStream() }
    }

    @AfterEach
    fun tearDown() = files.close()

    private fun displays(outerActive: Boolean, innerActive: Boolean, innerId: Int? = 12) = """
        {"result":{"displays":[
            {"type":{"integrated":{}},"displayId":7,"primary":true,"active":$outerActive},
            {"type":{"integrated":{}},"displayId":$innerId,"primary":false,"active":$innerActive},
            {"type":{"external":{}},"displayId":15,"active":true}
        ]}}
    """.trimIndent()

    @Test
    fun `recording fails when there is no unique active built-in display`() {
        for (active in listOf(true, false)) {
            val json = displays(outerActive = active, innerActive = active)
            assertThrows(IllegalStateException::class.java) { LocalSimulatorUtils.recordingDisplayId(json) }
        }
    }

    @Test
    fun `recording fails when the active display has no id`() {
        val json = displays(outerActive = false, innerActive = true, innerId = null)

        assertThrows(IllegalStateException::class.java) { LocalSimulatorUtils.recordingDisplayId(json) }
    }

    @Test
    fun `a fold during startup replaces the recorder with the active display`() {
        withDisplays(outer, inner, inner) {
            simulator.startScreenRecording(Buffer()).close()
            assertThat(selectedDisplays).containsExactly("7", "12").inOrder()
            assertThat(files.tempFiles.single().listFiles()).isEmpty()
            verify(exactly = 2) { recorder.waitFor(any(), any()) }
        }
    }

    @Test
    fun `a failed start retries on the newly active display`() {
        every { recorder.inputStream } returns "RECORDING_FAILED".byteInputStream() andThen
            "RECORDING_STARTED".byteInputStream()
        every { recorder.exitValue() } returns 1 andThen 0
        withDisplays(outer, inner, inner) {
            simulator.startScreenRecording(Buffer()).close()
            assertThat(selectedDisplays).containsExactly("7", "12").inOrder()
            verify(exactly = 2) { recorder.waitFor(any(), any()) }
        }
    }

    @Test
    fun `a failed start on an unchanged display preserves the recorder error`() {
        every { recorder.inputStream } returns "RECORDING_FAILED exit_code=1".byteInputStream()
        withDisplays(outer, outer) {
            val error = assertThrows(IllegalStateException::class.java) { simulator.startScreenRecording(Buffer()) }
            assertThat(error).hasMessageThat().contains("RECORDING_FAILED exit_code=1")
            assertThat(selectedDisplays).containsExactly("7")
        }
    }

    @Test
    fun `a failed display recheck preserves the recorder startup error`() {
        every { recorder.inputStream } returns "RECORDING_FAILED exit_code=1".byteInputStream()
        withDisplays(outer, "{}") {
            val error = assertThrows(IllegalStateException::class.java) { simulator.startScreenRecording(Buffer()) }
            assertThat(error).hasMessageThat().contains("RECORDING_FAILED exit_code=1")
            assertThat(error.suppressed.single()).hasMessageThat().contains("Missing devicectl display list")
        }
    }

    @Test
    fun `single display keeps the default without probing again`() {
        withDisplays(single) {
            simulator.startScreenRecording(Buffer()).close()
            simulator.startScreenRecording(Buffer()).close()
            assertThat(selectedDisplays).containsExactly("", "")
        }
    }

    @Test
    fun `older Xcode can record a single display without devicectl`() {
        withDisplays("", "Screen Type: Integrated", devicectlExitCode = 64) {
            simulator.startScreenRecording(Buffer()).close()
            assertThat(selectedDisplays).containsExactly("")
        }
    }

    @Test
    fun `failed display lookup cannot start a default recording on a foldable`() {
        withDisplays("", "Screen Type: Integrated\nScreen Type: Integrated", devicectlExitCode = 64) {
            assertThrows(IllegalStateException::class.java) { simulator.startScreenRecording(Buffer()) }
            assertThat(selectedDisplays).isEmpty()
        }
    }

    @Test
    fun `unrecognized display output cannot select the default screen`() {
        withDisplays("{}", "unknown") {
            assertThrows(IllegalStateException::class.java) { simulator.startScreenRecording(Buffer()) }
            assertThat(selectedDisplays).isEmpty()
        }
    }

    @Test
    fun `a second display change stops the retry`() {
        withDisplays(outer, inner, outer) {
            assertThrows(IllegalStateException::class.java) { simulator.startScreenRecording(Buffer()) }
            assertThat(selectedDisplays).containsExactly("7", "12").inOrder()
            verify(exactly = 2) { recorder.waitFor(any(), any()) }
        }
    }

    @Test
    fun `session teardown finishes an open recording before removing temporary files`() {
        withDisplays(single) {
            val output = Buffer()
            val recording = simulator.startScreenRecording(output)
            installer(files).close()

            assertThat(output.size).isGreaterThan(0L)
            assertThat(files.tempFiles.filter { it.exists() }).isEmpty()
            recording.close()
            verify(exactly = 1) { recorder.waitFor(any(), any()) }
        }
    }

    @Test
    fun `session teardown preserves the recording error when cleanup also fails`() {
        val handler = spyk(files)
        val cleanupFailure = IllegalStateException("cleanup failed")
        every { handler.close() } throws cleanupFailure
        withDisplays(single, video = byteArrayOf()) {
            simulator.startScreenRecording(Buffer())

            val error = assertThrows(IllegalStateException::class.java) { installer(handler).close() }

            assertThat(error).hasMessageThat().contains("file size 0")
            assertThat(error.suppressed.asList()).containsExactly(cleanupFailure)
        }
    }

    private fun installer(handler: TempFileHandler) = LocalXCTestInstaller(
        "device", deviceType = IOSDeviceType.SIMULATOR, defaultPort = 0,
        reinstallDriver = false,
        iOSDriverConfig = LocalXCTestInstaller.IOSDriverConfig(true, "", Context.CLI, null),
        deviceController = simulator, tempFileHandler = handler, logsDir = files.createTempDirectory(),
    )

    @Test
    fun `a recorder startup failure reaches the caller and stops the process`() {
        every { recorder.inputStream } returns "RECORDING_FAILED".byteInputStream()
        withDisplays(single) {
            val error = assertThrows(IllegalStateException::class.java) { simulator.startScreenRecording(Buffer()) }
            assertThat(error).hasMessageThat().contains("RECORDING_FAILED")
            verify { recorder.waitFor(any(), any()) }
        }
    }

    @Test
    fun `nonzero exit preserves the recorded bytes but still fails on stop`() {
        every { recorder.exitValue() } returns 1
        withDisplays(single) {
            val output = Buffer()
            val recording = simulator.startScreenRecording(output)
            val error = assertThrows(IllegalStateException::class.java) { recording.close() }
            assertThat(error).hasMessageThat().contains("simctl exited with code 1")
            assertThat(output.readByteArray()).isEqualTo(sample)
            assertThat(files.tempFiles.single().listFiles()).isEmpty()
        }
    }

    @Test
    fun `empty recordings fail on stop`() {
        withDisplays(single, video = byteArrayOf()) {
            val recording = simulator.startScreenRecording(Buffer())
            val error = assertThrows(IllegalStateException::class.java) { recording.close() }
            assertThat(error).hasMessageThat().contains("file size 0")
        }
    }

    @Test
    fun `stop terminates simctl and its shell if the recorder does not exit`() {
        val simctl = mockk<ProcessHandle>(relaxed = true)
        every { recorder.waitFor(any(), any()) } returns false
        every { recorder.isAlive } returns true
        every { recorder.descendants() } returns Stream.of(simctl)

        withDisplays(single) {
            val recording = simulator.startScreenRecording(Buffer())
            assertThrows(IllegalStateException::class.java) { recording.close() }
            verify { simctl.destroyForcibly() }
            verify { recorder.destroyForcibly() }
        }
    }

    private fun withDisplays(
        vararg responses: String,
        devicectlExitCode: Int = 0,
        video: ByteArray = sample,
        test: () -> Unit,
    ) {
        val displays = responses.iterator()
        val environment = mutableMapOf<String, String>()
        val query = mockk<ProcessBuilder>()
        every { query.redirectError(any<ProcessBuilder.Redirect>()) } returns query
        every { query.start() } returns mockk(relaxed = true) {
            every { waitFor(any(), any()) } returns true
            every { exitValue() } returns devicectlExitCode andThen 0
        }
        mockkConstructor(ProcessBuilder::class, localToThread = true) {
            every { anyConstructed<ProcessBuilder>().redirectOutput(any<File>()) } answers {
                firstArg<File>().writeText(displays.next())
                query
            }
            every { anyConstructed<ProcessBuilder>().environment() } returns environment
            every { anyConstructed<ProcessBuilder>().start() } answers {
                selectedDisplays += environment["RECORDING_DISPLAY_ID"]
                File(environment.getValue("RECORDING_PATH")).writeBytes(video)
                recorder
            }
            test()
        }
    }
}
