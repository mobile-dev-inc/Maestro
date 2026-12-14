package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.ClientProcess
import maestro.cli.analytics.PostHogStandIn
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * `maestro test`, which the client runs itself: it asks the engine which flows there are and on which devices,
 * and for one run after another. The engine is a fake one. See [ClientProcess].
 */
class TestCommandTest : ClientProcess() {

    private val stopped get() = dir.resolve("engines-stopped.txt")
    private val runs get() = dir.resolve("state").resolve("maestro").resolve("tests")

    private fun flows(folder: String, vararg names: String): Path {
        val flows = Files.createDirectories(dir.resolve(folder))
        names.forEach { Files.writeString(flows.resolve("$it.yaml"), "appId: com.example.app\n---\n- tapOn: Search\n") }
        return flows
    }

    private fun test(vararg arguments: String, up: String? = null, postHog: PostHogStandIn? = null, environment: Map<String, String> = emptyMap()): Exited =
        client(
            "test", *arguments,
            postHog = postHog,
            environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "FAKE_ENGINE_STOPPED" to stopped.toString()) +
                listOfNotNull(up?.let { "FAKE_ENGINE_UP" to it }) + environment,
        )

    private fun said(): String = Files.readString(stdout).replace("\r\n", "\n")

    /** What has a fake engine write down what it is asked, and when it is told to stop. */
    private val fakeEngine get() = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "FAKE_ENGINE_STOPPED" to stopped.toString())

    /** How many times an engine was asked to run a flow. */
    private fun ranTimes(): Int = if (Files.exists(requests)) asked("run").size else 0

    private fun asked(method: String): List<String> = Files.readAllLines(requests).filter { "\"method\":\"$method\"" in it }

    /** The folder of the one run there was. */
    private fun run(): Path = Files.list(runs).use { it.toList() }.single()

    @Test
    fun `the flows of a folder run one after another on the device that is up, and one that fails fails the run`() {
        flows("flows", "a", "c", "failing-b")

        val client = test("flows")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(1)
        assertThat(said()).startsWith(
            """

            Waiting for flows to complete...
            [Passed] A (9ms)
            [Passed] C (9ms)
            [Failed] FAILING-B (7ms) (Element not found: Search)

            1/3 Flow Failed

            """.trimIndent() + "\n"
        )
        assertThat(clientErrors()).isEmpty()
        assertThat(engineAsked()).containsExactly("plan", "devices", "run", "run", "run").inOrder()
        // The engine is started for its API, with a folder for its log: the one the run's files go to.
        assertThat(engineStarted().arguments).containsExactly("--logs", run().toString()).inOrder()
        for ((run, flow) in asked("run").zip(listOf("A", "C", "FAILING-B"))) {
            assertThat(run).contains("\"device\":\"fake-1\"")
            assertThat(run).contains("\"artifacts\":${jsonText(run().resolve(flow).toString())}")
            assertThat(run).contains("\"MAESTRO_SHARD_ID\":\"1\",\"MAESTRO_SHARD_INDEX\":\"0\"")
            assertThat(run).contains("\"reinstall_driver\":true")
            assertThat(run).contains("\"ai_output\":${jsonText(run().toString())}")
            assertThat(Files.isDirectory(run().resolve(flow))).isTrue()
        }
        assertThat(Files.readAllLines(stopped)).hasSize(1)
    }

    @Test
    fun `flows that all pass make a run that passed, and nobody is told about the cloud`() {
        flows("flows", "a", "b")

        val client = test("flows", "-e", "GREETING=hi", "--no-reinstall-driver", "--headless", "--screen-size", "800x600")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(said()).isEqualTo("\nWaiting for flows to complete...\n[Passed] A (9ms)\n[Passed] B (9ms)\n\n2/2 Flows Passed in ${duration()}\n\n")
        val run = asked("run").first()
        assertThat(run).contains("\"GREETING\":\"hi\"")
        assertThat(run).contains("\"reinstall_driver\":false")
        assertThat(run).contains("\"headless\":true")
        assertThat(run).contains("\"screen_size\":\"800x600\"")
    }

    @Test
    fun `someone whose flows failed is told about the cloud, once a day, and so is someone with many flows`() {
        flows("flows", "a", "failing-b")
        flows("many-flows", "a", "b", "c", "d", "e", "f")

        test("flows")
        assertThat(said()).contains("Debug tests faster by easy access to test recordings, maestro logs, screenshots, and more.")
        test("flows")
        assertThat(said()).doesNotContain("Debug tests faster")

        test("many-flows")
        assertThat(said()).startsWith("╭")
        assertThat(said()).contains("Get results faster by executing flows in parallel on Maestro Cloud virtual devices.")
        assertThat(said().indexOf("Get results faster")).isLessThan(said().indexOf("Waiting for flows to complete..."))
        test("many-flows")
        assertThat(said()).doesNotContain("Get results faster")

        // A CI system is told nothing of the kind.
        Files.delete(dir.resolve("state/maestro/promotion-state.json"))
        test("flows", environment = mapOf("CI" to "true"))
        assertThat(said()).doesNotContain("Debug tests faster")
    }

    @Test
    fun `flows that run in order stop at the first that fails, and the others still run`() {
        flows("ordered-flows", "a", "failing-b", "z")
        flows("partly-ordered-flows", "first-failing", "first-next", "other")

        assertThat(test("ordered-flows").exitCode).isEqualTo(1)
        assertThat(said()).contains(
            "[Passed] A (9ms)\n[Failed] FAILING-B (7ms) (Element not found: Search)\n\n" +
                "Flow FAILING-B failed and continueOnFailure is set to false, aborting running sequential Flows\n\n\n1/2 Flow Failed\n"
        )
        assertThat(asked("run")).hasSize(2)

        Files.delete(requests)
        assertThat(test("partly-ordered-flows").exitCode).isEqualTo(1)
        assertThat(said()).contains("[Failed] FIRST-FAILING (7ms) (Element not found: Search)\n\nFlow FIRST-FAILING failed")
        assertThat(said()).contains("[Passed] OTHER (9ms)\n\n1/2 Flow Failed\n")
        assertThat(asked("run")).hasSize(2)
    }

    @Test
    fun `a report is written of the flows, by the name, tags and properties the engine has for each`() {
        flows("tagged-flows", "a", "failing-b")

        assertThat(test("--format", "junit", "--test-suite-name", "The suite", "tagged-flows").exitCode).isEqualTo(1)

        val report = Files.readString(dir.resolve("report.xml"))
        assertThat(report).contains("<testsuite name=\"The suite\" device=\"Fake Phone\" tests=\"2\" failures=\"1\"")
        assertThat(report).contains("<testcase id=\"A\" name=\"A\" classname=\"A\"")
        assertThat(report).contains("<property name=\"owner\" value=\"accounts\"/>")
        assertThat(report).contains("<property name=\"tags\" value=\"smoke\"/>")
        assertThat(report).contains("<failure>Element not found: Search</failure>")
    }

    @Test
    fun `one flow that a report is wanted of is run by the client too, and the report goes where it was asked`() {
        val flows = flows("flows", "a")

        val client = test("--format", "html-detailed", "--output", "out/report.html".replace("out/", ""), flows.resolve("a.yaml").toString())

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(said()).contains("[Passed] A (9ms)\n\n1/1 Flow Passed in ")
        val report = Files.readString(dir.resolve("report.html"))
        // Every command that ran, in the order they started: those the flow does not show, and what the engine added.
        val steps = Regex("<span class=\"step-name\">([^<]*)</span>").findAll(report).map { it.groupValues[1] }.toList()
        assertThat(steps).containsExactly(
            "1. Define variables", "2. Apply configuration", "3. Tap on Search, the first", "4. Run flow", "5. Press back",
        ).inOrder()
    }

    @Test
    fun `a flow that cannot be read has failed, and the report says why in full`() {
        flows("flows", "a", "unreadable")

        assertThat(test("--format", "junit", "flows").exitCode).isEqualTo(1)

        assertThat(said()).contains("[Passed] A (9ms)\n[Failed] UNREADABLE (0s) (Config Section Required)\n\n1/2 Flow Failed\n")
        assertThat(Files.readString(dir.resolve("report.xml")))
            .contains("<failure>&gt; Config Section Required\n\n  A flow starts with its configuration</failure>")
    }

    @Test
    fun `--shard-split deals the flows out to the devices that are up, each with an engine of its own`() {
        flows("flows", "a", "b", "c")

        val client = test("--shard-split", "2", "--format", "junit", "flows", up = "fake-1,fake-2")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(said()).startsWith("Will split 3 flows across 2 shards (approx. 2 flows per shard)\n")
        assertThat(said()).contains("[shard 1] Waiting for flows to complete...\n")
        assertThat(said()).contains("[shard 1] [Passed] A (9ms)\n[shard 1] [Passed] C (9ms)\n\n[shard 1] 2/2 Flows Passed in ")
        assertThat(said()).contains("[shard 2] [Passed] B (9ms)\n\n[shard 2] 1/1 Flow Passed in ")
        assertThat(said()).contains("│   Passed: 3/3             │\n│   [ Fake Tablet ] - 2/2   │\n│   [ Fake Phone ] - 1/1    │\n")
        val onTablet = asked("run").filter { "\"device\":\"fake-2\"" in it }
        val onPhone = asked("run").filter { "\"device\":\"fake-1\"" in it }
        assertThat(onTablet).hasSize(2)
        assertThat(onPhone).hasSize(1)
        assertThat(onTablet.first()).contains("\"MAESTRO_SHARD_ID\":\"1\",\"MAESTRO_SHARD_INDEX\":\"0\"")
        assertThat(onTablet.first()).contains(jsonText(run().resolve("A-shard-1").toString()))
        assertThat(onPhone.single()).contains("\"MAESTRO_SHARD_ID\":\"2\",\"MAESTRO_SHARD_INDEX\":\"1\"")
        assertThat(onPhone.single()).contains(jsonText(run().resolve("B-shard-2").toString()))
        assertThat(Files.readAllLines(stopped)).hasSize(2)
        val report = Files.readString(dir.resolve("report.xml"))
        assertThat(report).contains("device=\"Fake Tablet\" tests=\"2\"")
        assertThat(report).contains("device=\"Fake Phone\" tests=\"1\"")
    }

    @Test
    fun `--shard-all runs every flow on each device, one file too`() {
        val flows = flows("flows", "a")

        val client = test("--shard-all", "2", flows.resolve("a.yaml").toString(), up = "fake-1,fake-5")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(said()).startsWith("Will run 2 shards, with all 1 flows in each shard\n")
        assertThat(said()).contains("│   Passed: 2/2             │\n│   [ Fake Phone ] - 1/1    │\n│   [ Fake iPhone ] - 1/1   │\n")
        assertThat(asked("run").map { Regex("\"device\":\"([^\"]*)\"").find(it)!!.groupValues[1] }).containsExactly("fake-1", "fake-5")
    }

    @Test
    fun `shards that cannot be had are said before anything runs`() {
        flows("flows", "a", "b")
        flows("ordered-flows", "a", "b")

        assertThat(test("--shard-split", "3", "flows", up = "fake-1,fake-2").exitCode).isEqualTo(1)
        assertThat(said()).isEqualTo("\nYou have 2 devices connected, which is not enough to run 3 shards. Missing 1 device(s).\n\n")
        assertThat(clientErrors()).isEqualTo("Not enough devices connected (2) to run the requested number of shards (3).\n")

        assertThat(test("--shard-split", "2", "--shard-all", "2", "flows").exitCode).isEqualTo(1)
        assertThat(Files.readString(stderr)).isEqualTo("Options --shard-split and --shard-all are mutually exclusive.\n")

        assertThat(test("--shard-split", "2", "ordered-flows", up = "fake-1,fake-2").exitCode).isEqualTo(1)
        assertThat(clientErrors()).isEqualTo("Cannot run sharded tests with sequential execution\n")

        Files.delete(requests)
        assertThat(test("--shard-split", "3", "flows", up = "fake-1,fake-2,fake-5").exitCode).isEqualTo(0)
        assertThat(said()).startsWith(
            "\nRequested 3 shards, but it cannot be higher than the number of flows (2). Will use 2 shards instead.\n" +
                "Will split 2 flows across 2 shards (1 flows per shard)\n"
        )
        assertThat(asked("run")).hasSize(2)

        Files.delete(requests)
        assertThat(test("--shards", "2", "flows", up = "fake-1,fake-2").exitCode).isEqualTo(0)
        assertThat(said()).startsWith(
            "\n--shards option is deprecated and will be removed in the next Maestro version. Use --shard-split or --shard-all instead.\n" +
                "Will split 2 flows across 2 shards (1 flows per shard)\n"
        )
    }

    @Test
    fun `the flows run on the device that was asked for, or on those of the platform`() {
        flows("flows", "a", "b")
        val up = "fake-1,fake-2,fake-5"
        fun devices() = asked("run").map { Regex("\"device\":\"([^\"]*)\"").find(it)!!.groupValues[1] }.also { Files.delete(requests) }

        assertThat(test("--device", "fake-5", "flows", up = up).exitCode).isEqualTo(0)
        assertThat(devices()).containsExactly("fake-5", "fake-5")

        // Asked of maestro, as of the command.
        assertThat(client("--udid", "fake-2", "test", "flows", environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "FAKE_ENGINE_UP" to up)).exitCode).isEqualTo(0)
        assertThat(devices()).containsExactly("fake-2", "fake-2")

        assertThat(test("--platform", "ios", "flows", up = up).exitCode).isEqualTo(0)
        assertThat(devices()).containsExactly("fake-5", "fake-5")

        assertThat(test("--device", "fake-3", "flows", up = up).exitCode).isEqualTo(1)
        assertThat(clientErrors()).isEqualTo("Device fake-3 was requested, but it is not connected.\n")
        assertThat(asked("run")).isEmpty()

        assertThat(test("--platform", "windows", "flows", up = up).exitCode).isEqualTo(1)
        assertThat(clientErrors()).isEqualTo("Unknown platform: 'windows'. Must be one of: Android, iOS, Web\n")
    }

    @Test
    fun `flows for a browser run in the browser, whichever devices are up`() {
        flows("browser-flows", "a", "b")

        val client = test("browser-flows")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(said()).startsWith("\nWeb support is in Beta. We would appreciate your feedback!\n\n\nWaiting for flows to complete...\n")
        assertThat(asked("run")).hasSize(2)
        asked("run").forEach { assertThat(it).contains("\"device\":\"chromium\"") }
    }

    @Test
    fun `the files of a run go where the user says, or where the workspace does`() {
        flows("flows", "a")
        flows("configured-flows", "a")
        // As the client was told, or as it reads from the folder it runs in, which the system may know by another name.
        val here = dir.toRealPath()
        fun String.fromHere() = if (startsWith(here.toString())) this else replace(dir.toString(), here.toString())
        fun artifacts() = Regex("\"artifacts\":\"([^\"]*)\"").find(asked("run").single())!!.groupValues[1].replace("\\\\", "\\").fromHere()
            .also { Files.delete(requests) }
        /** [folder], then a folder named for when the run started, then the flow's. */
        fun inRunOf(folder: Path) = Regex.escape(folder.toString() + java.io.File.separator) + "\\d{4}-\\d\\d-\\d\\d_\\d{6}" + Regex.escape(java.io.File.separator + "A")

        test("--format", "junit", "flows")
        assertThat(artifacts()).matches(inRunOf(here.resolve("state").resolve("maestro").resolve("tests")))

        test("--format", "junit", "--test-output-dir", dir.resolve("kept").toString(), "flows")
        assertThat(artifacts()).matches(inRunOf(here.resolve("kept")))

        // The workspace says where, from the folder maestro runs in, and what its plan asks for goes with each run.
        test("--format", "junit", "configured-flows")
        assertThat(asked("run").single()).contains("\"from_plan\":true")
        assertThat(artifacts()).matches(inRunOf(here.resolve("results")))

        // The user's word comes before the workspace's.
        test("--format", "junit", "--test-output-dir", dir.resolve("kept").toString(), "configured-flows")
        assertThat(artifacts()).matches(inRunOf(here.resolve("kept")))

        test("--format", "junit", "--debug-output", dir.resolve("debug").toString(), "flows")
        assertThat(artifacts()).matches(inRunOf(here.resolve("debug").resolve(".maestro").resolve("tests")))
        // The engine's log goes with them.
        assertThat(engineStarted().arguments.last().fromHere() + java.io.File.separator + "A")
            .matches(inRunOf(here.resolve("debug").resolve(".maestro").resolve("tests")))

        test("--format", "junit", "--debug-output", dir.resolve("flat").toString(), "--flatten-debug-output", "flows")
        assertThat(artifacts()).isEqualTo(here.resolve("flat").resolve("A").toString())
    }

    @Test
    fun `--verbose has the engine print its log`() {
        flows("flows", "a", "b")

        client("--verbose", "test", "flows")

        assertThat(engineStarted().arguments).containsAtLeast("--logs", "--verbose")
    }

    @Test
    fun `what the engine finds wrong with the flows is said, and nothing runs`() {
        flows("unrunnable-flows", "a", "b")

        val client = test("unrunnable-flows")

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(said()).isEqualTo("\n")
        assertThat(clientErrors()).isEqualTo("Flow inclusion pattern(s) did not match any Flow files\n")
        assertThat(engineAsked()).containsExactly("plan")
    }

    @Test
    fun `what is wrong with the options is said before an engine is started`() {
        flows("flows", "a", "b")

        assertThat(test("--config", "no-such.yaml", "flows").exitCode).isEqualTo(1)
        assertThat(Files.readString(stderr)).isEqualTo("The config file ${dir.toRealPath().resolve("no-such.yaml")} does not exist.\n")
        assertThat(Files.exists(report)).isFalse()

        assertThat(test("--screen-size", "big", "flows").exitCode).isEqualTo(1)
        assertThat(Files.readString(stderr)).isEqualTo("Invalid screen size format. Please use the format {Width}x{Height}, e.g. 1920x1080.\n")
        assertThat(Files.exists(report)).isFalse()
    }

    @Test
    fun `several flows cannot be run again and again as they change, which is the client's to say`() {
        flows("flows", "a", "b")

        val client = test("--continuous", "flows")

        assertThat(client.exitCode).isEqualTo(2)
        assertThat(clientErrors()).startsWith("Continuous mode is not supported when running multiple flows. (flows)\nUsage: maestro test [-ch]")
        assertThat(asked("run")).isEmpty()
        // The engine was asked through its API, and never handed the command.
        assertThat(engineStarted().arguments).doesNotContain("test")
    }

    @Test
    fun `the client reports how a run of its own started and ended`() {
        flows("flows", "a", "failing-b")

        PostHogStandIn().use { postHog ->
            assertThat(test("flows", postHog = postHog).exitCode).isEqualTo(1)

            assertThat(postHog.events().map { it.name })
                .containsExactly("maestro_cli_command_run", "workspace_run_started", "workspace_run_finished")
            assertThat(postHog.event("workspace_run_finished").properties).containsAtLeast("status", "ERROR")
        }

        PostHogStandIn().use { postHog ->
            // A run that could not be made has failed too.
            assertThat(test("--device", "fake-3", "flows", postHog = postHog).exitCode).isEqualTo(1)

            assertThat(postHog.event("workspace_run_finished").properties).containsAtLeast("status", "ERROR")
        }
    }

    @Test
    fun `--analyze has the files the run left sent to Maestro Cloud, and puts the report with them`() {
        flows("flows", "a", "b")

        PostHogStandIn().use { cloud ->
            val client = test("--analyze", "--api-url", cloud.url, "--api-key", "the-key", "flows")

            assertWithMessage(said() + clientErrors()).that(client.exitCode).isEqualTo(0)
            assertThat(asked("run").first()).contains("\"analyze\":true")
            // The fake engine keeps no file. The run still has a folder, and nothing in it to analyse.
            assertThat(said()).contains("No screenshots or debug artifacts found for analysis.")
            assertThat(cloud.analyses()).isEmpty()
        }

        PostHogStandIn().use { cloud ->
            val kept = Files.createDirectories(dir.resolve("kept")).toRealPath()
            Files.writeString(kept.resolve("maestro.log"), "a log")

            val client = test("--analyze", "--api-url", cloud.url, "--api-key", "the-key", "--debug-output", kept.toString(), "--flatten-debug-output", "flows")

            assertWithMessage(said() + clientErrors()).that(client.exitCode).isEqualTo(0)
            assertThat(cloud.analyses().single().authorization).isEqualTo("Bearer the-key")
            assertThat(Files.readString(kept.resolve("insights-report.html"))).isEqualTo("<html>the report</html>")
            assertThat(said()).contains("The analysis is at file://${kept.resolve("insights-report.html")}")
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "Windows has no signal to die of")
    fun `an interrupted run ends its engines, and the client dies of the interrupt`() {
        val perl = listOf(
            "perl", "-e",
            "my \$pid = fork; unless (\$pid) { \$SIG{INT} = 'DEFAULT'; exec @ARGV } waitpid \$pid, 0; print \$? & 127",
        )
        assumeTrue(runCatching { ProcessBuilder("perl", "-e", "1").start().waitFor() == 0 }.getOrDefault(false), "perl is not installed")
        flows("flows", "waiting-a", "b")
        val underPerl = start(
            "test", "flows",
            under = perl,
            environment = mapOf("FAKE_ENGINE_STOPPED" to stopped.toString(), "FAKE_ENGINE_RELEASE" to dir.resolve("never").toString()),
        )
        waitUntil { Files.exists(stdout) && Files.readString(stdout).contains("Waiting for flows to complete...") }
        val client = underPerl.children().findFirst().get()
        val engine = client.children().findFirst().get()

        assertThat(ProcessBuilder("kill", "-INT", client.pid().toString()).start().waitFor()).isEqualTo(0)

        assertThat(underPerl.waitFor(30, TimeUnit.SECONDS)).isTrue()
        assertThat(Files.readString(stdout).lines().last()).isEqualTo("2")
        assertThat(engine.isAlive).isFalse()
        assertThat(Files.readAllLines(stopped)).hasSize(1)
        // The run did not fail: it was stopped, and there is nothing to say about that.
        assertThat(clientErrors()).isEmpty()
        assertThat(said()).doesNotContain("[Failed]")
    }

    @Test
    fun `one flow on its own has its commands shown as they run`() {
        flows("flows", "a")

        val client = test("flows/a.yaml", "-e", "GREETING=hi")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        // What the engine has to say of a command once its scripts are evaluated comes after the command was
        // printed, and what it runs besides the flow's commands is not printed at all.
        assertThat(said()).isEqualTo(
            """
            Running on Fake Phone
             > Flow A
            Tap on Search... COMPLETED
            Run flow...
              Press back... COMPLETED
            Run flow... COMPLETED

            """.trimIndent()
        )
        assertThat(clientErrors()).isEmpty()
        assertThat(engineAsked()).containsExactly("plan", "devices", "run").inOrder()
        // The engine is asked through its API, and is not handed the command.
        assertThat(engineStarted().arguments).containsExactly("--logs", run().toString()).inOrder()
        val run = asked("run").single()
        assertThat(run).contains("\"device\":\"fake-1\"")
        assertThat(run).contains("\"artifacts\":${jsonText(run().resolve("A").toString())}")
        assertThat(run).contains("\"GREETING\":\"hi\"")
        assertThat(run).contains("\"MAESTRO_SHARD_ID\":\"1\",\"MAESTRO_SHARD_INDEX\":\"0\"")
        assertThat(run).contains("\"ai_output\":${jsonText(run().toString())}")
    }

    @Test
    fun `one flow that failed says why under its commands, and where its files are`() {
        flows("flows", "failing-a")

        val client = test("flows/failing-a.yaml")

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(said()).startsWith(
            """
            Running on Fake Phone
             > Flow FAILING-A
            Tap on Search... FAILED

            Element not found: Search

            Nothing on the screen reads Search

            ==== Debug output (logs & screenshots) ====

            ${run()}

            """.trimIndent()
        )
        // Someone whose flow failed is told about the cloud, as they are after a suite.
        assertThat(said()).contains("Debug tests faster by easy access to test recordings")
        assertThat(clientErrors()).isEmpty()
    }

    @Test
    fun `one flow that stopped for another reason than a command says the reason in full`() {
        flows("flows", "crashing-a")

        val client = test("flows/crashing-a.yaml")

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(said()).startsWith(
            "Running on Fake Phone\n > Flow CRASHING-A\nTap on Search...TypeError: no such thing\n\tat a script\n\n" +
                "==== Debug output (logs & screenshots) ====\n\n${run()}\n"
        )
        assertThat(clientErrors()).isEmpty()
    }

    @Test
    fun `one flow that cannot be read is an error, with nothing of it to show`() {
        flows("flows", "unreadable")

        val client = test("flows/unreadable.yaml")

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(said()).isEqualTo("\n")
        assertThat(clientErrors()).isEqualTo("> Config Section Required\n\n  A flow starts with its configuration\n")
    }

    @Test
    fun `one flow is drawn over and over where the output can be drawn over`() {
        flows("flows", "a")

        val client = client("--ansi", "test", "flows/a.yaml", environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString()))

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        // The output is a file, so that the codes that move the cursor are left out, and the frames follow each other.
        val frames = said().split("Running on Fake Phone\n").map { frame -> frame.lines().map { it.trimEnd() }.filter { it.isNotEmpty() } }
        assertThat(frames[1]).containsExactly(" ║", " ║  > Flow: A", " ║", " ║    🔲   Tap on Search", " ║    🔲   Run flow", " ║").inOrder()
        assertThat(frames.last()).containsExactly(" ║", " ║  > Flow: A", " ║", " ║    ✅   Tap on Search, the first", " ║    ✅   Run flow", " ║").inOrder()
        // What a command runs is shown while it runs.
        assertThat(frames).contains(listOf(" ║", " ║  > Flow: A", " ║", " ║    ✅   Tap on Search, the first", " ║    ⏳   Run flow", " ║      ⏳   Press back", " ║"))
    }

    @Test
    fun `one flow is reported as a run of one flow, and analysed when asked`() {
        flows("flows", "failing-a")

        PostHogStandIn().use { postHog ->
            assertThat(test("flows/failing-a.yaml", postHog = postHog).exitCode).isEqualTo(1)

            assertThat(postHog.events().map { it.name }).containsExactly("maestro_cli_command_run", "test_run_started", "test_run_finished")
            assertThat(postHog.event("test_run_finished").properties).containsAtLeast("status", "ERROR")
        }

        PostHogStandIn().use { cloud ->
            val kept = Files.createDirectories(dir.resolve("kept")).toRealPath()
            Files.writeString(kept.resolve("maestro.log"), "a log")

            val client = test("--analyze", "--api-url", cloud.url, "--api-key", "the-key", "--debug-output", kept.toString(), "--flatten-debug-output", "flows/failing-a.yaml")

            assertThat(client.exitCode).isEqualTo(1)
            assertThat(asked("run").last()).contains("\"analyze\":true")
            assertThat(cloud.analyses().single().authorization).isEqualTo("Bearer the-key")
            assertThat(said()).contains("The analysis is at file://${kept.resolve("insights-report.html")}")
        }
    }

    @Test
    fun `--continuous runs the flow again each time it changes, and each time ENTER is pressed`() {
        val flow = flows("flows", "a").resolve("a.yaml")

        val client = start("test", "--continuous", "flows/a.yaml", environment = fakeEngine)
        try {
            waitUntil { ranTimes() == 1 && said().contains("✅   Run flow") }
            // What the flow is made of is the engine's to say.
            assertThat(asked("plan").last()).contains("\"workspace\":true")
            assertThat(said()).contains(" ║  > Press [ENTER] to restart the Flow")
            // A flow that is run over and over leaves no files.
            assertThat(asked("run").single()).doesNotContain("\"artifacts\"")
            assertThat(asked("run").single()).doesNotContain("\"ai_output\"")

            Files.writeString(flow, "appId: com.example.app\n---\n- tapOn: Something else\n")
            waitUntil { ranTimes() == 2 }

            // Written again as it was, it has not changed.
            Files.writeString(flow, "appId: com.example.app\n---\n- tapOn: Something else\n")
            Thread.sleep(1500)
            assertThat(ranTimes()).isEqualTo(2)

            client.outputStream.write("\n".toByteArray())
            client.outputStream.flush()
            waitUntil { ranTimes() == 3 }
            // The runs were one engine's, which stays connected to the device.
            assertThat(Files.exists(stopped)).isFalse()
        } finally {
            client.destroy()
            assertThat(client.waitFor(30, TimeUnit.SECONDS)).isTrue()
        }
        assertThat(Files.readAllLines(stopped)).hasSize(1)
    }

    @Test
    fun `--continuous ends a run that is still going when the flow changes, with its engine`() {
        val flow = flows("flows", "waiting-a").resolve("waiting-a.yaml")

        val client = start("test", "--continuous", "flows/waiting-a.yaml", environment = fakeEngine + ("FAKE_ENGINE_RELEASE" to dir.resolve("never").toString()))
        try {
            waitUntil { ranTimes() == 1 && said().contains("🔲   Tap on Search") }

            Files.writeString(flow, "appId: com.example.app\n---\n- tapOn: Something else\n")

            // The engine API has no way to stop a run: the engine is ended, and another runs the flow.
            waitUntil { ranTimes() == 2 }
            assertThat(Files.readAllLines(stopped)).hasSize(1)
            assertThat(said()).contains("Interrupted")
            assertThat(client.isAlive).isTrue()
        } finally {
            client.destroy()
            assertThat(client.waitFor(30, TimeUnit.SECONDS)).isTrue()
        }
        // Nothing went wrong that is the user's to read: all there is on stderr is each engine's greeting.
        assertThat(Files.readAllLines(stderr).toSet()).containsExactly("Fake engine, ready when you are")
    }

    @Test
    fun `--continuous says what is wrong with a flow it cannot read, and runs it again once it changes`() {
        val flow = flows("flows", "unreadable").resolve("unreadable.yaml")

        val client = start("test", "--continuous", "flows/unreadable.yaml", environment = fakeEngine)
        try {
            waitUntil { said().contains("> Config Section Required") }
            assertThat(said()).contains("  A flow starts with its configuration")
            assertThat(client.isAlive).isTrue()

            Files.writeString(flow, "appId: com.example.app\n---\n- tapOn: Something else\n")
            waitUntil { ranTimes() == 2 }
        } finally {
            client.destroy()
            assertThat(client.waitFor(30, TimeUnit.SECONDS)).isTrue()
        }
    }

    @Test
    fun `--continuous shows a command that failed as failed, and goes on waiting`() {
        flows("flows", "failing-a")

        val client = start("test", "--continuous", "flows/failing-a.yaml", environment = fakeEngine)
        try {
            waitUntil { said().contains("❌   Tap on Search, the first") }
            Thread.sleep(500)
            // Why it failed is not said here, nor where the files of the run are: there are none.
            assertThat(said()).doesNotContain("Element not found")
            assertThat(said()).doesNotContain("Debug output")
            assertThat(client.isAlive).isTrue()
        } finally {
            client.destroy()
            assertThat(client.waitFor(30, TimeUnit.SECONDS)).isTrue()
        }
    }

    /** How a suite's duration is printed: this one took next to no time. */
    private fun duration(): String = Regex("Passed in (\\d+ms|\\d+s)").find(said())!!.groupValues[1]
}
