package maestro.orchestra.yaml

import com.google.common.truth.Truth.assertThat
import maestro.KeyCode
import maestro.Point
import maestro.ScrollDirection
import maestro.SwipeDirection
import maestro.TapRepeat
import maestro.device.DeviceOrientation
import maestro.orchestra.AddMediaCommand
import maestro.orchestra.AirplaneValue
import maestro.orchestra.ApplyConfigurationCommand
import maestro.orchestra.AssertConditionCommand
import maestro.orchestra.AssertDarkModeCommand
import maestro.orchestra.AssertLightModeCommand
import maestro.orchestra.AssertScreenshotCommand
import maestro.orchestra.BackPressCommand
import maestro.orchestra.ClearKeychainCommand
import maestro.orchestra.ClearStateCommand
import maestro.orchestra.Command
import maestro.orchestra.Condition
import maestro.orchestra.CopyTextFromCommand
import maestro.orchestra.DarkModeValue
import maestro.orchestra.DefineVariablesCommand
import maestro.orchestra.ElementSelector
import maestro.orchestra.EraseTextCommand
import maestro.orchestra.EvalScriptCommand
import maestro.orchestra.HideKeyboardCommand
import maestro.orchestra.InputRandomCommand
import maestro.orchestra.InputRandomType
import maestro.orchestra.InputTextCommand
import maestro.orchestra.KillAppCommand
import maestro.orchestra.LaunchAppCommand
import maestro.orchestra.MaestroCommand
import maestro.orchestra.MaestroConfig
import maestro.orchestra.MaestroOnFlowComplete
import maestro.orchestra.MaestroOnFlowStart
import maestro.orchestra.OpenLinkCommand
import maestro.orchestra.PasteTextCommand
import maestro.orchestra.PressKeyCommand
import maestro.orchestra.RepeatCommand
import maestro.orchestra.RunFlowCommand
import maestro.orchestra.RunScriptCommand
import maestro.orchestra.ScrollCommand
import maestro.orchestra.ScrollUntilVisibleCommand
import maestro.orchestra.SetAirplaneModeCommand
import maestro.orchestra.SetDarkModeCommand
import maestro.orchestra.SetLocationCommand
import maestro.orchestra.SetOrientationCommand
import maestro.orchestra.SetPermissionsCommand
import maestro.orchestra.StartRecordingCommand
import maestro.orchestra.StopAppCommand
import maestro.orchestra.StopRecordingCommand
import maestro.orchestra.SwipeCommand
import maestro.orchestra.TakeScreenshotCommand
import maestro.orchestra.TapOnElementCommand
import maestro.orchestra.TapOnPointV2Command
import maestro.orchestra.ToggleAirplaneModeCommand
import maestro.orchestra.ToggleDarkModeCommand
import maestro.orchestra.TravelCommand
import maestro.orchestra.WaitForAnimationToEndCommand
import maestro.orchestra.error.FlowPathOutsideWorkspace
import maestro.orchestra.error.SyntaxError
import maestro.orchestra.error.ValidationError
import maestro.orchestra.yaml.junit.YamlCommandsExtension
import maestro.orchestra.yaml.junit.YamlFile
import maestro.utils.FileAccessScope
import maestro.utils.PathOutsideScope
import org.junit.Assert.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.writeText

@Suppress("JUnitMalformedDeclaration")
@ExtendWith(YamlCommandsExtension::class)
internal class YamlCommandReaderTest {

    @Test
    fun launchApp(
        @YamlFile("002_launchApp.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
                ApplyConfigurationCommand(MaestroConfig(
                    appId = "com.example.app"
                )),
                LaunchAppCommand(
                    appId = "com.example.app"
                ),
        )
    }

    @Test
    fun launchApp_withClearState(
        @YamlFile("003_launchApp_withClearState.yaml") commands: List<Command>
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
            )),
            LaunchAppCommand(
                appId = "com.example.app",
                clearState = true,
            ),
        )
    }

    @Test
    fun config_unknownKeys(
        @YamlFile("008_config_unknownKeys.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
                ext = mapOf(
                    "extra" to true,
                    "extraMap" to mapOf(
                        "keyA" to "valueB"
                    ),
                    "extraArray" to listOf("itemA")
                )
            )),
            LaunchAppCommand(
                appId = "com.example.app",
            ),
        )
    }

    @Test
    fun launchApp_otherPackage(
        @YamlFile("017_launchApp_otherPackage.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
            )),
            LaunchAppCommand(
                appId = "com.other.app"
            ),
        )
    }

    @Test
    fun backPress_string(
        @YamlFile("018_backPress_string.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
            )),
            BackPressCommand(),
        )
    }

    @Test
    fun scroll_string(
        @YamlFile("019_scroll_string.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
            )),
            ScrollCommand(),
        )
    }

    @Test
    fun config_name(
        @YamlFile("020_config_name.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
                name = "Example Flow"
            )),
            LaunchAppCommand(
                appId = "com.example.app"
            ),
        )
    }

    @Test
    fun config_junit_properties(
        @YamlFile("033_config_junit_properties.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
                name = "Login Test",
                properties = mapOf(
                    "junitId" to "TC-LOGIN-001",
                    "junitClassname" to "com.example.tests.LoginTest"
                )
            )),
            LaunchAppCommand(
                appId = "com.example.app"
            ),
        )
    }

    // Misc. tests

    @Test
    fun readFromZip() {
        val resource = this::class.java.getResource("/YamlCommandReaderTest/flow.zip")!!.toURI()
        assertThat(resource.scheme).isEqualTo("file")

        val commands = FileSystems.newFileSystem(Paths.get(resource), null as ClassLoader?).use { fs ->
            YamlCommandReader.readCommands(fs.getPath("flow.yaml"))
        }

        assertThat(commands).isEqualTo(commands(
            ApplyConfigurationCommand(
                config = MaestroConfig(
                    appId = "com.example.app"
                )
            ),
            LaunchAppCommand(
                appId = "com.example.app"
            )
        ))
    }

    @Test
    fun `readCommands resolves without a bound when no scope is given`() {
        // Build a flow that references an absolute media path. With no scope argument,
        // readCommands falls through to the default, which resolves an absolute path
        // unchanged.
        val workspace = Files.createTempDirectory("workspace").toRealPath()
        val media = Files.createTempFile("elsewhere", ".png").toRealPath()

        val flow = workspace.resolve("flow.yaml")
        Files.writeString(
            flow,
            """
            appId: com.example.app
            ---
            - addMedia:
                files:
                  - "$media"
            """.trimIndent()
        )

        val commands = YamlCommandReader.readCommands(flow)

        assertThat(commands).isNotEmpty()
    }

    @Test
    fun `readCommands rejects a runFlow path that resolves outside the workspace scoped with under`() {
        // Build a workspace with a flow that runs a sibling outside the root.
        val workspace = Files.createTempDirectory("workspace").toRealPath()
        val outside = Files.createTempDirectory("outside").toRealPath()
        Files.writeString(outside.resolve("other.yaml"), "appId: com.example\n---\n- back")

        val flow = workspace.resolve("flow.yaml")
        Files.writeString(
            flow,
            """
            appId: com.example
            ---
            - runFlow: ../${outside.fileName}/other.yaml
            """.trimIndent()
        )

        assertThrows(FlowPathOutsideWorkspace::class.java) {
            YamlCommandReader.readCommands(flow, FileAccessScope.under(workspace))
        }
    }

    @Test
    fun `readCommands surfaces an outside-workspace path as a ValidationError`() {
        val workspace = Files.createTempDirectory("workspace").toRealPath()
        val outside = Files.createTempDirectory("outside").toRealPath()
        Files.writeString(outside.resolve("other.yaml"), "appId: com.example\n---\n- back")

        val flow = workspace.resolve("flow.yaml")
        Files.writeString(
            flow,
            """
            appId: com.example
            ---
            - runFlow: ../${outside.fileName}/other.yaml
            """.trimIndent()
        )

        val thrown = assertThrows(ValidationError::class.java) {
            YamlCommandReader.readCommands(flow, FileAccessScope.under(workspace))
        }
        assertThat(thrown).isInstanceOf(FlowPathOutsideWorkspace::class.java)
    }

    @Test
    fun onFlowStartCompleteHooks(
        @YamlFile("022_on_flow_start_complete.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(
                config = MaestroConfig(
                    appId = "com.example.app",
                    onFlowStart = MaestroOnFlowStart(
                        commands = commands(
                            BackPressCommand()
                        )
                    ),
                    onFlowComplete = MaestroOnFlowComplete(
                        commands = commands(
                            ScrollCommand()
                        )
                    )
                )
            ),
            LaunchAppCommand(
                appId = "com.example.app"
            )
        )
    }

    @Test
    fun labels(
        @YamlFile("023_labels.yaml") commands: List<Command>,
    ) {
        // sourceDescription mirrors the literal `file:` from YAML; scriptDir is
        // the absolute parent of the resolved script, used by the JS engine to
        // anchor relative file lookups.
        val testResourcesUri = YamlCommandReaderTest::class.java.classLoader
            .getResource("YamlCommandReaderTest/023_runScript_test.js")?.toURI()
        val expectedScriptDir = testResourcesUri?.let { java.nio.file.Paths.get(it).parent.toString() }

        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(
                config=MaestroConfig(
                    appId="com.example.app"
                )
            ),

            // Taps
            TapOnElementCommand(
                selector = ElementSelector(idRegex = "foo"),
                retryIfNoChange = false,
                waitUntilVisible = false,
                longPress = false,
                label = "Tap on the important button"
            ),
            TapOnElementCommand(
                selector = ElementSelector(idRegex = "foo"),
                retryIfNoChange = false,
                waitUntilVisible = false,
                longPress = false,
                repeat = TapRepeat(
                    repeat = 2,
                    delay = 100L
                ),
                label = "Tap on the important button twice"
            ),
            TapOnElementCommand(
                selector = ElementSelector(idRegex = "foo"),
                retryIfNoChange = false,
                waitUntilVisible = false,
                longPress = true,
                label = "Press and hold the important button"
            ),
            TapOnPointV2Command(
                point = "50%,50%",
                retryIfNoChange = false,
                longPress = false,
                label = "Tap on the middle of the screen"
            ),

            //Assertions
            AssertConditionCommand(
                condition = Condition(visible = ElementSelector(idRegex = "bar")),
                label = "Check that the important number is visible"
            ),
            AssertConditionCommand(
                condition = Condition(notVisible = ElementSelector(idRegex = "bar2")),
                label = "Check that the secret number is invisible"
            ),
            AssertConditionCommand(
                condition = Condition(
                    scriptCondition = "\${5 == 5}"
                ),
                label = "Check that five is still what we think it is"
            ),


            // Inputs
            InputTextCommand(
                text = "correct horse battery staple",
                label = "Enter my secret password"
            ),
            InputRandomCommand(
                inputType = InputRandomType.TEXT_EMAIL_ADDRESS,
                label = "Enter a random email address"
            ),
            InputRandomCommand(
                inputType = InputRandomType.TEXT_PERSON_NAME,
                length = 8,
                label = "Enter a random person's name"
            ),
            InputRandomCommand(
                inputType = InputRandomType.NUMBER,
                length = 5,
                label = "Enter a random number"
            ),
            InputRandomCommand(
                inputType = InputRandomType.TEXT,
                length = 20,
                label = "Enter a random string"
            ),
            PressKeyCommand(
                code = KeyCode.ENTER,
                label = "Press the enter key"
            ),

            // Other
            BackPressCommand(
                label = "Go back to the previous screen"
            ),
            ClearKeychainCommand(
                label = "Clear the keychain"
            ),
            ClearStateCommand(
                appId = "com.example.app",
                label = "Wipe the app state"
            ),
            CopyTextFromCommand(
                selector = ElementSelector(idRegex = "foo"),
                label = "Copy the important text"
            ),
            EraseTextCommand(
                charactersToErase = 5,
                label = "Erase the last 5 characters"
            ),
            AssertConditionCommand(
                condition = Condition(visible = ElementSelector(textRegex="Some important text")),
                timeout = "1000",
                label = "Wait until the important text is visible"
            ),
            EvalScriptCommand(
                scriptString = "return 5;",
                label = "Get the number 5"
            ),
            HideKeyboardCommand(
                label = "Hide the keyboard"
            ),
            LaunchAppCommand(
                appId = "com.some.other",
                clearState = true,
                label = "Launch some other app"
            ),
            OpenLinkCommand(
                link = "https://www.example.com",
                autoVerify = false,
                browser = false,
                label = "Open the example website"
            ),
            PasteTextCommand(
                label = "Paste the important text"
            ),
            RunFlowCommand(
                config = null,
                commands = commands(
                    AssertConditionCommand(
                        condition = Condition(scriptCondition = "\${5 == 5}")
                    )
                ),
                label = "Check that five is still what we think it is"
            ),
            RunScriptCommand(
                script = "const myNumber = 1 + 1;",
                condition = null,
                sourceDescription = "023_runScript_test.js",
                scriptDir = expectedScriptDir,
                label = "Run some special calculations"
            ),
            SetOrientationCommand(
                orientation = DeviceOrientation.LANDSCAPE_LEFT,
                label = "Set the device orientation"
            ),
            ScrollCommand(
                label = "Scroll down"
            ),
            ScrollUntilVisibleCommand(
                selector = ElementSelector(textRegex = "Footer"),
                direction = ScrollDirection.DOWN,
                timeout = "20000",
                scrollDuration = "40",
                visibilityPercentage = 100,
                label = "Scroll to the bottom",
                centerElement = false
            ),
            SetLocationCommand(
                latitude = "12.5266",
                longitude = "78.2150",
                label = "Set Location to Test Laboratory"
            ),
            StartRecordingCommand(
                path = "recording.mp4",
                label = "Start recording a video"
            ),
            StopAppCommand(
                appId = "com.some.other",
                label = "Stop that other app from running"
            ),
            StopRecordingCommand(
                label = "Stop recording the video"
            ),
            TakeScreenshotCommand(
                path = "baz",
                label = "Snap this for later evaluation"
            ),
            TravelCommand(
                points = listOf(
                    TravelCommand.GeoPoint("0.0","0.0"),
                    TravelCommand.GeoPoint("0.1","0.0"),
                    TravelCommand.GeoPoint("0.1","0.1"),
                    TravelCommand.GeoPoint("0.0","0.1"),
                ),
                speedMPS = 2000.0,
                label = "Run around the north pole"
            ),
            WaitForAnimationToEndCommand(
                timeout = "4000",
                label = "Wait for the thing to stop spinning"
            ),
            SwipeCommand(
                direction = SwipeDirection.DOWN,
                label = "Swipe down a bit"
            ),
            AddMediaCommand(
                mediaPaths = listOf(Paths.get("build/resources/test/YamlCommandReaderTest/023_image.png").toAbsolutePath().toString()),
                label = "Add a picture to the device"
            ),
            SetAirplaneModeCommand(
                value = AirplaneValue.Enable,
                label = "Turn on airplane mode for testing"
            ),
            ToggleAirplaneModeCommand(
                label = "Toggle airplane mode for testing"
            ),
            SetDarkModeCommand(
                value = DarkModeValue.Enable,
                label = "Turn on dark mode for testing"
            ),
            ToggleDarkModeCommand(
                label = "Toggle dark mode for testing"
            ),
            AssertDarkModeCommand(
                label = "Assert dark mode is enabled"
            ),
            AssertLightModeCommand(
                label = "Assert dark mode is disabled"
            ),
            RepeatCommand(
                condition = Condition(visible = ElementSelector(textRegex = "Some important text")),
                commands = listOf(
                    MaestroCommand(
                        command = TapOnElementCommand(
                            selector = ElementSelector(idRegex = "foo"),
                            retryIfNoChange = false,
                            waitUntilVisible = false,
                            longPress = false,
                            label = "Tap on the important button"
                        )
                    ),
                    MaestroCommand(
                        command = TapOnElementCommand(
                            selector = ElementSelector(idRegex = "bar"),
                            retryIfNoChange = false,
                            waitUntilVisible = false,
                            longPress = false,
                            label = "Tap on the other important button"
                        )
                    )
                ),
                label = "Tap the 2 buttons until the text goes away"
            ),
        )
    }

    @Test
    fun commands_with_string_non_string(@YamlFile("024_string_non_string_commands.yaml") commands: List<Command>,) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(
                config= MaestroConfig(appId= "com.example.app")
            ),
            InputTextCommand(text = "correct horse battery staple"),
            InputTextCommand(text = "correct horse battery staple"),
            InputTextCommand(text = "4"),
            InputTextCommand(text = "false"),
            InputTextCommand(text = "1683113805263"),
            InputTextCommand(text = "4.12"),
            AssertConditionCommand(
                condition = Condition(
                    scriptCondition = "true"
                )
            ),
            AssertConditionCommand(
                condition = Condition(
                    scriptCondition = "323"
                )
            ),
            EvalScriptCommand(
                scriptString = "true"
            ),
            EvalScriptCommand(
                scriptString = "2 + 1"
            ),
            EvalScriptCommand(
                scriptString = "2"
            ),
            EvalScriptCommand(
                scriptString = "false == false"
            ),
            TapOnElementCommand(
                ElementSelector(
                    textRegex = "Hello",
                ),
                retryIfNoChange = false,
                waitUntilVisible = false,
                longPress = false
            ),
            TapOnElementCommand(
                selector = ElementSelector(textRegex = "Hello"),
                repeat = TapRepeat(2, TapOnElementCommand.DEFAULT_REPEAT_DELAY),
                retryIfNoChange = false,
                waitUntilVisible = false,
                longPress = false
            ),
            TapOnElementCommand(
                selector = ElementSelector(textRegex = "Hello"),
                longPress = true,
                retryIfNoChange = false,
                waitUntilVisible = false
            ),
            AssertConditionCommand(
                condition = Condition(
                    visible = ElementSelector(textRegex = "Hello"),
                ),
            ),
            CopyTextFromCommand(ElementSelector(textRegex = "Hello")),
            BackPressCommand(),
            BackPressCommand(),
            HideKeyboardCommand(),
            HideKeyboardCommand(),
            ScrollCommand(),
            ScrollCommand(),
            ClearKeychainCommand(),
            ClearKeychainCommand(),
            PasteTextCommand(),
            PasteTextCommand(),
        )
    }

    @Test
    fun killApp(
        @YamlFile("025_killApp.yaml") commands: List<Command>,
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app"
            )),
            KillAppCommand(
                appId = "com.example.app"
            ),
        )
    }

    @Test
    fun waitToSettleTimeoutMsCommands(
        @YamlFile("027_waitToSettleTimeoutMs.yaml") commands: List<Command>
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app"
            )),
            ScrollUntilVisibleCommand(
                selector = ElementSelector(idRegex = "maybe-later"),
                direction = ScrollDirection.DOWN,
                waitToSettleTimeoutMs = 50,
                centerElement = false,
                visibilityPercentage = 100
            ),
            SwipeCommand(
                startRelative = "90%, 50%",
                endRelative = "10%, 50%",
                waitToSettleTimeoutMs = 50
            ),
            SwipeCommand(
                direction = SwipeDirection.LEFT,
                duration = 400L,
                waitToSettleTimeoutMs = 50
            ),
            SwipeCommand(
                direction = SwipeDirection.LEFT,
                duration = 400L,
                elementSelector = ElementSelector(idRegex = "feeditem_identifier"),
                waitToSettleTimeoutMs = 50,
            ),
            SwipeCommand(
                startPoint = Point(x = 100, y = 200),
                endPoint = Point(x = 300, y = 400),
                waitToSettleTimeoutMs = 50,
                duration = 400L
            )
        )
    }

    // Element-relative tap tests
    @Test
    fun `element-relative swipe with text selector and percentage coordinates`(
        @YamlFile("030_swipe_from_point_percentage.yaml") commands: List<Command>
    ) {
        val swipeCommand = commands[1] as SwipeCommand

        assertThat(swipeCommand.direction).isEqualTo(SwipeDirection.LEFT)
        assertThat(swipeCommand.elementSelector?.textRegex).isEqualTo("Card A")
        assertThat(swipeCommand.relativePoint).isEqualTo("50%, 85%")
        assertThat(swipeCommand.originalDescription)
            .isEqualTo("Swiping in LEFT direction on \"Card A\" at 50%, 85%")
    }

    @Test
    fun `element-relative swipe with id selector and absolute coordinates`(
        @YamlFile("030_swipe_from_point_absolute.yaml") commands: List<Command>
    ) {
        val swipeCommand = commands[1] as SwipeCommand

        assertThat(swipeCommand.direction).isEqualTo(SwipeDirection.UP)
        assertThat(swipeCommand.elementSelector?.idRegex).isEqualTo("feeditem_identifier")
        assertThat(swipeCommand.relativePoint).isEqualTo("25, 75")
        assertThat(swipeCommand.originalDescription)
            .isEqualTo("Swiping in UP direction on id: feeditem_identifier at 25, 75")
    }

    @Test
    fun `element-relative tap with text selector and percentage coordinates`(
        @YamlFile("029_element_relative_tap_text_percentage.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.textRegex).isEqualTo("Submit")
        assertThat(tapCommand.relativePoint).isEqualTo("50%, 90%")
        assertThat(tapCommand.retryIfNoChange).isFalse() // YAML parsing sets default values
        assertThat(tapCommand.waitUntilVisible).isFalse() // YAML parsing sets default values
        assertThat(tapCommand.longPress).isFalse() // YAML parsing sets default values
        assertThat(tapCommand.optional).isFalse()

        // Verify the original description includes the point
        assertThat(tapCommand.originalDescription).isEqualTo("Tap on \"Submit\" at 50%, 90%")
    }

    @Test
    fun `element-relative tap with ID selector and absolute coordinates`(
        @YamlFile("029_element_relative_tap_id_absolute.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.idRegex).isEqualTo("submit-btn")
        assertThat(tapCommand.relativePoint).isEqualTo("25, 75")
        assertThat(tapCommand.originalDescription).isEqualTo("Tap on id: submit-btn at 25, 75")
    }

    @Test
    fun `element-relative tap with CSS selector`(
        @YamlFile("029_element_relative_tap_css.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.css).isEqualTo(".submit-button")
        assertThat(tapCommand.relativePoint).isEqualTo("75%, 25%")
        assertThat(tapCommand.originalDescription).isEqualTo("Tap on CSS: .submit-button at 75%, 25%")
    }

    @Test
    fun `element-relative tap with size selector`(
        @YamlFile("029_element_relative_tap_size.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.size?.width).isEqualTo(200)
        assertThat(tapCommand.selector.size?.height).isEqualTo(50)
        assertThat(tapCommand.relativePoint).isEqualTo("50%, 50%")
        assertThat(tapCommand.originalDescription).isEqualTo("Tap on Size: 200x50 at 50%, 50%")
    }

    @Test
    fun `element-relative tap with enabled selector`(
        @YamlFile("029_element_relative_tap_enabled.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.textRegex).isEqualTo("Submit")
        assertThat(tapCommand.selector.enabled).isTrue()
        assertThat(tapCommand.relativePoint).isEqualTo("25%, 75%")
        assertThat(tapCommand.originalDescription).isEqualTo("Tap on \"Submit\", enabled at 25%, 75%")
    }

    @Test
    fun `element-relative tap with index selector`(
        @YamlFile("029_element_relative_tap_index.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.textRegex).isEqualTo("Button")
        assertThat(tapCommand.selector.index).isEqualTo("2")
        assertThat(tapCommand.relativePoint).isEqualTo("50%, 90%")
        assertThat(tapCommand.originalDescription).isEqualTo("Tap on \"Button\", Index: 2 at 50%, 90%")
    }

    @Test
    fun `element-relative tap with label`(
        @YamlFile("029_element_relative_tap_label.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.textRegex).isEqualTo("Login")
        assertThat(tapCommand.relativePoint).isEqualTo("50%, 90%")
        assertThat(tapCommand.label).isEqualTo("Tap Login Button at Bottom")
        assertThat(tapCommand.originalDescription).isEqualTo("Tap on \"Login\" at 50%, 90%")
        assertThat(tapCommand.description()).isEqualTo("Tap Login Button at Bottom")
    }

    @Test
    fun `pure point tap (no element selector) - should create TapOnPointV2Command`(
        @YamlFile("029_pure_point_tap.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val pointCommand = commands[1] as TapOnPointV2Command

        // Then: Verify the real command structure
        assertThat(pointCommand.point).isEqualTo("50%, 90%")
        assertThat(pointCommand.retryIfNoChange).isFalse() // YAML parsing sets default values
        assertThat(pointCommand.longPress).isFalse() // YAML parsing sets default values
        assertThat(pointCommand.originalDescription).isEqualTo("Tap on point (50%, 90%)")
    }

    @Test
    fun `regular element tap (no point) - should create TapOnElementCommand without relativePoint`(
        @YamlFile("029_regular_element_tap.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.textRegex).isEqualTo("Submit")
        assertThat(tapCommand.relativePoint).isNull()
        assertThat(tapCommand.originalDescription).isEqualTo("Tap on \"Submit\"")
    }

    @Test
    fun `element-relative tap with repeat - should support both relativePoint and repeat`(
        @YamlFile("029_element_relative_tap_with_repeat.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.textRegex).isEqualTo("Submit")
        assertThat(tapCommand.relativePoint).isEqualTo("50%, 90%")
        assertThat(tapCommand.repeat).isNotNull()
        assertThat(tapCommand.repeat?.repeat).isEqualTo(3)
        assertThat(tapCommand.repeat?.delay).isEqualTo(100L)
        assertThat(tapCommand.retryIfNoChange).isFalse()
        assertThat(tapCommand.waitUntilVisible).isFalse()
        assertThat(tapCommand.longPress).isFalse()
        assertThat(tapCommand.optional).isFalse()

        // Verify the original description includes both the point and repeat info
        assertThat(tapCommand.originalDescription).isEqualTo("Tap x3 on \"Submit\" at 50%, 90%")
    }

    @Test
    fun `doubleTapOn with element-relative coordinates - should support both doubleTap and relativePoint`(
        @YamlFile("029_double_tap_element_relative.yaml") commands: List<Command>
    ) {
        // Given: YAML command parsed by real YamlCommandReader
        val tapCommand = commands[1] as TapOnElementCommand

        // Then: Verify the real command structure
        assertThat(tapCommand.selector.textRegex).isEqualTo("Submit")
        assertThat(tapCommand.relativePoint).isEqualTo("50%, 90%")
        assertThat(tapCommand.repeat).isNotNull()
        assertThat(tapCommand.repeat?.repeat).isEqualTo(2)
        assertThat(tapCommand.repeat?.delay).isEqualTo(TapOnElementCommand.DEFAULT_REPEAT_DELAY)
        assertThat(tapCommand.retryIfNoChange).isFalse()
        assertThat(tapCommand.waitUntilVisible).isFalse()
        assertThat(tapCommand.longPress).isFalse()
        assertThat(tapCommand.optional).isFalse()

        // Verify the original description includes both the point and double-tap info
        assertThat(tapCommand.originalDescription).isEqualTo("Double tap on \"Submit\" at 50%, 90%")
    }

    @Test
    fun setPermissions(
        @YamlFile("030_setPermissions.yaml") commands: List<Command>
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
            )),
            SetPermissionsCommand(
                appId = "com.example.app",
                permissions = mapOf("all" to "deny", "notifications" to "unset")
            ),
        )
    }

    @Test
    fun `setOrientation with literal and env variable value`(
        @YamlFile("031_setOrientation.yaml") commands: List<Command>
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
            )),
            DefineVariablesCommand(
                env = mapOf("orientation_portrait" to "PORTRAIT")
            ),
            SetOrientationCommand(
                orientation = $$"${orientation_portrait}"
            ),
            SetOrientationCommand(
                orientation = DeviceOrientation.LANDSCAPE_LEFT
            ),
        )

        assertThat((commands[3] as SetOrientationCommand).resolvedOrientation())
            .isEqualTo(DeviceOrientation.LANDSCAPE_LEFT)
    }

    @Test
    fun `setOrientation with invalid env variable value`(
        @YamlFile("032_setOrientation_error.yaml") commands: List<Command>
    ) {
        assertThat(commands).containsExactly(
            ApplyConfigurationCommand(MaestroConfig(
                appId = "com.example.app",
            )),
            DefineVariablesCommand(
                env = mapOf("orientation" to "invalid_orientation")
            ),
            SetOrientationCommand(
                orientation = $$"${orientation}"
            )
        )

        val error = assertThrows(IllegalStateException::class.java) {
            (commands[2] as SetOrientationCommand).resolvedOrientation()
        }
        assertThat(error).hasMessageThat().contains("Unknown orientation: \${orientation}")
    }


    @Test
    fun `assertScreenshot thresholdPercentage accepts env variable, literal, and default`(
        @YamlFile("034_assertScreenshot_threshold_env.yaml") commands: List<Command>
    ) {
        val screenshotCommands = commands.filterIsInstance<AssertScreenshotCommand>()

        assertThat(screenshotCommands.map { it.thresholdPercentage })
            .containsExactly($$"${THRESHOLD_PERCENTAGE}", "90", "95")
            .inOrder()
    }

    @Test
    fun `findUnknownWorkspaceConfigKeys returns empty for valid keys`() {
        val config = """
            flows:
              - "*"
            includeTags:
              - smoke
        """.trimIndent()
        assertThat(YamlCommandReader.findUnknownWorkspaceConfigKeys(config)).isEmpty()
    }

    @Test
    fun `findUnknownWorkspaceConfigKeys detects unknown keys`() {
        val config = """
            flows:
              - "*"
            tapOn: some button
            invalidKey: true
        """.trimIndent()
        assertThat(YamlCommandReader.findUnknownWorkspaceConfigKeys(config))
            .containsExactly("tapOn", "invalidKey")
    }

    @Test
    fun `findUnknownWorkspaceConfigKeys returns null for malformed yaml`() {
        val config = "not: valid: yaml: ["
        assertThat(YamlCommandReader.findUnknownWorkspaceConfigKeys(config)).isNull()
    }

    @Test
    fun `findUnknownWorkspaceConfigKeys returns null for non-map yaml`() {
        val config = "- launchApp"
        assertThat(YamlCommandReader.findUnknownWorkspaceConfigKeys(config)).isNull()
    }

    @TempDir lateinit var dir: Path

    private fun readFlow(yaml: String): List<MaestroCommand> {
        val flowPath = dir.resolve("flow.yaml")
        flowPath.writeText(yaml)
        return YamlCommandReader.readCommands(flowPath)
    }

    // A list index has no field name, and a value read on its own has no path at all: wrapException used to
    // throw on both, so the loader's message was a fallback that didn't say what was wrong.
    @Test
    fun `a nested list in the config tags is an incorrect format of tags`() {
        val error = assertThrows(SyntaxError::class.java) { readFlow("appId: a\ntags: [[android]]\n---\n- back\n") }
        assertThat(error).hasMessageThat().contains("Incorrect Format: tags")
    }

    @Test
    fun `a list where a value was expected is an incorrect format`() {
        val error = assertThrows(SyntaxError::class.java) { readFlow("appId: a\n---\n- pressKey:\n    - a\n") }
        assertThat(error).hasMessageThat().contains("Incorrect Format")
    }

    @Test
    fun `a nested list in containsDescendants is an incorrect format`() {
        val error = assertThrows(SyntaxError::class.java) {
            readFlow("appId: a\n---\n- tapOn:\n    containsDescendants:\n      - [x]\n")
        }
        assertThat(error).hasMessageThat().contains("Incorrect Format")
    }

    @Test
    fun `pressKey supports optional duration and new tvOS remote keys`() {
        val commands = readFlow(
            """
            appId: a
            ---
            - pressKey:
                key: Remote Dpad Center
                duration: 1500
            - pressKey: Remote Page Up
            - pressKey: Remote Page Down
            - pressKey: Remote Guide
            - pressKey: Remote TV Provider
            - pressKey: Remote 123
            - pressKey: Remote Four Colors
            """.trimIndent()
        )
        val pressKeys = commands.mapNotNull { it.pressKeyCommand }
        assertThat(pressKeys).containsExactly(
            PressKeyCommand(code = KeyCode.REMOTE_CENTER, duration = 1500L),
            PressKeyCommand(code = KeyCode.REMOTE_PAGE_UP),
            PressKeyCommand(code = KeyCode.REMOTE_PAGE_DOWN),
            PressKeyCommand(code = KeyCode.REMOTE_GUIDE),
            PressKeyCommand(code = KeyCode.REMOTE_TV_PROVIDER),
            PressKeyCommand(code = KeyCode.REMOTE_ONE_TWO_THREE),
            PressKeyCommand(code = KeyCode.REMOTE_FOUR_COLORS),
        ).inOrder()
    }

    @Test
    fun `pressKey rejects non-positive duration`() {
        assertThrows(SyntaxError::class.java) {
            readFlow("appId: a\n---\n- pressKey:\n    key: Remote Dpad Center\n    duration: 0\n")
        }
        assertThrows(SyntaxError::class.java) {
            readFlow("appId: a\n---\n- pressKey:\n    key: Remote Dpad Center\n    duration: -100\n")
        }
    }

    private fun commands(vararg commands: Command): List<MaestroCommand> =
        commands.map(::MaestroCommand).toList()
}
