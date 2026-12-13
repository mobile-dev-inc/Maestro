package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.ClientProcess
import org.jcodec.api.awt.AWTSequenceEncoder
import org.jcodec.common.io.NIOUtils
import org.jcodec.common.model.Rational
import org.jcodec.containers.mp4.demuxer.MP4Demuxer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * `maestro record`, which the client runs itself: it has the engine run the flow and record the screen, and
 * makes the video. The engine is a fake one, whose recording of the screen is one the test made. See [ClientProcess].
 */
class RecordCommandTest : ClientProcess() {

    private val screen get() = dir.resolve("recorded-by-the-device.mp4")

    private val fakeEngine get() = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "FAKE_ENGINE_RECORDING" to screen.toString())

    /** Two seconds of a screen that changes colour every half second. */
    @BeforeEach
    fun recordScreen() {
        NIOUtils.writableFileChannel(screen.toString()).use { out ->
            val encoder = AWTSequenceEncoder(out, Rational.R(2, 1))
            for (color in listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE)) {
                val image = BufferedImage(64, 128, BufferedImage.TYPE_3BYTE_BGR)
                image.createGraphics().apply { this.color = color; fillRect(0, 0, 64, 128); dispose() }
                encoder.encodeImage(image)
            }
            encoder.finish()
        }
    }

    private fun flow(name: String): String {
        Files.writeString(Files.createDirectories(dir.resolve("flows")).resolve(name), "a flow")
        return "flows/$name"
    }

    private fun asked(method: String): String = Files.readAllLines(requests).single { "\"method\":\"$method\"" in it }

    /** How many frames the video at [file] has, which it has to be a video to say. */
    private fun frames(file: Path): Int = NIOUtils.readableChannel(file.toFile()).use { channel ->
        val track = MP4Demuxer.createMP4Demuxer(channel).videoTracks.single()
        generateSequence { track.nextFrame() }.count()
    }

    @Test
    fun `runs the flow with the screen recorded, shows its commands, and makes a video of the two`() {
        val client = client("--no-ansi", "record", flow("login.yaml"), "videos/login.mp4", "-e", "USER=ada", environment = fakeEngine)

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        // The flow as `maestro test` shows one, on output that cannot be drawn over.
        assertThat(Files.readString(stdout).lines().filter { it.isNotBlank() }).containsExactly(
            "Running on Fake Phone",
            "Running on Fake Phone",
            " > Flow LOGIN",
            "Tap on Search... COMPLETED",
            "Run flow...",
            "  Press back... COMPLETED",
            "Run flow... COMPLETED",
            // How far the video is, where a bar cannot be drawn.
            ".".repeat(50),
        ).inOrder()
        // The video is where it was asked for, in a folder that was not there.
        val video = dir.resolve("videos").resolve("login.mp4")
        assertThat(frames(video)).isAtLeast(4)
        assertThat(clientErrors()).contains("Rendering video - This may take some time...")
        assertThat(clientErrors()).contains(video.toRealPath().toString())

        assertThat(engineAsked()).containsExactly("plan", "devices", "run").inOrder()
        val run = asked("run")
        assertThat(run).contains(""""device":"fake-1"""")
        assertThat(run).contains(""""USER":"ada"""")
        // The run leaves its files where the runs of flows do, and what its AI commands find with them.
        val folder = Files.list(dir.resolve("state").resolve("maestro").resolve("tests")).use { it.toList() }.single()
        assertThat(run).contains(""""artifacts":${jsonText(folder.resolve("LOGIN").toString())}""")
        assertThat(run).contains(""""options":{"ai_output":${jsonText(folder.toString())}}""")
        assertThat(engineStarted().arguments).containsExactly("--logs", folder.toString()).inOrder()
        // What the device recorded was the client's to keep only until the video was made.
        val recording = Paths.get(Regex(""""recording":"([^"]+)"""").find(run)!!.groupValues[1].replace("\\\\", "\\"))
        assertThat(recording.isAbsolute).isTrue()
        assertThat(Files.exists(recording)).isFalse()
    }

    @Test
    fun `the video goes with the files of the run when it is given no place, and a flow that failed has one too`() {
        val client = client("--no-ansi", "record", flow("failing.yaml"), "--debug-output", "debug", environment = fakeEngine)

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(Files.readString(stdout)).contains("Tap on Search... FAILED")
        assertThat(Files.readString(stdout)).contains("Element not found: Search")
        val folder = Files.list(dir.resolve("debug").resolve(".maestro").resolve("tests")).use { it.toList() }.single()
        assertThat(frames(folder.resolve("maestro-recording.mp4"))).isAtLeast(4)
    }

    @Test
    fun `what the user asks for goes to the engine, by the names it has for it`() {
        Files.writeString(dir.resolve("config.yaml"), "a configuration")
        val client = client(
            "--no-ansi", "--device", "fake-2", "--platform", "android", "--host", "10.0.0.2", "--port", "5038", "--driver-host-port", "7100", "--verbose",
            "record", flow("login.yaml"), "--config", "config.yaml", "--apple-team-id", "TEAM", "--local",
            environment = fakeEngine + ("FAKE_ENGINE_UP" to "fake-1,fake-2"),
        )

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(asked("plan")).contains(""""config":${jsonText(dir.toRealPath().resolve("config.yaml").toString())}""")
        assertThat(asked("devices")).contains(""""options":{"host":"10.0.0.2","port":5038,"driver_host_port":7100}""")
        assertThat(asked("run")).contains(""""device":"fake-2"""")
        assertThat(asked("run")).contains(""""options":{"host":"10.0.0.2","port":5038,"driver_host_port":7100,"apple_team_id":"TEAM","platform":"android","ai_output":""")
        assertThat(engineStarted().arguments.last()).isEqualTo("--verbose")
    }

    @Test
    fun `what is wrong with the command line takes no engine to say`() {
        val missing = client("record", "nowhere.yaml")
        assertThat(missing.exitCode).isEqualTo(2)
        assertThat(clientErrors()).startsWith("File not found: nowhere.yaml")

        Files.createDirectories(dir.resolve("flows"))
        val folder = client("record", "flows")
        assertThat(folder.exitCode).isEqualTo(2)
        assertThat(clientErrors()).startsWith("Only single Flows are supported by \"maestro record\". flows is a directory.")

        val config = client("record", flow("login.yaml"), "--config", "nowhere.yaml")
        assertThat(config.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim()).isEqualTo("The config file ${dir.toRealPath().resolve("nowhere.yaml")} does not exist.")

        // A file stands where the folder for the video would have to be.
        val video = client("record", flow("login.yaml"), "flows/login.yaml/video.mp4")
        assertThat(video.exitCode).isEqualTo(1)
        assertThat(clientErrors()).startsWith("Could not create the folder for the video: ")

        assertThat(Files.exists(report)).isFalse()
    }

    @Test
    fun `a flow for a browser is not recorded, and one the engine cannot run is said`() {
        Files.writeString(Files.createDirectories(dir.resolve("browser-flows")).resolve("search.yaml"), "a flow")
        val browser = client("record", "browser-flows/search.yaml", environment = fakeEngine)
        assertThat(browser.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim()).isEqualTo("'record' command does not support web flows yet.")
        assertThat(engineAsked()).containsExactly("plan")

        Files.delete(requests)
        val unknown = client("--device", "nowhere", "record", flow("login.yaml"), environment = fakeEngine)
        assertThat(unknown.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim()).isEqualTo("Device with id nowhere is not connected")
        assertThat(engineAsked()).containsExactly("plan", "devices").inOrder()

        // A flow that cannot be read never ran, and there is nothing to make a video of.
        Files.delete(requests)
        val unreadable = client("record", flow("unreadable.yaml"), "video.mp4", environment = fakeEngine)
        assertThat(unreadable.exitCode).isEqualTo(1)
        assertThat(clientErrors()).contains("Config Section Required")
        assertThat(Files.exists(dir.resolve("video.mp4"))).isFalse()
    }

    @Test
    fun `with more than one device up, the user is asked which`() {
        val client = client("--no-ansi", "record", flow("login.yaml"), environment = fakeEngine + ("FAKE_ENGINE_UP" to "fake-1,fake-5"), stdin = "2\n")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).contains("Multiple running devices detected. Choose a device to run on.")
        assertThat(asked("run")).contains(""""device":"fake-5"""")
    }
}
