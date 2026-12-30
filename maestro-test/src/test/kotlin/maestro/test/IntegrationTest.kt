package maestro.test

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import maestro.device.AppCrashReport
import maestro.device.CapturedDeviceArtifact
import maestro.device.DeviceOrientation
import maestro.KeyCode
import maestro.DeviceConnectionException
import maestro.DeviceUnreachableException
import maestro.Maestro
import maestro.MaestroException
import maestro.Point
import maestro.ScreenRecording
import maestro.SwipeDirection
import maestro.orchestra.ApplyConfigurationCommand
import maestro.orchestra.ArtifactKind
import maestro.orchestra.AssertConditionCommand
import maestro.orchestra.AssertDarkModeCommand
import maestro.orchestra.BackPressCommand
import maestro.orchestra.Condition
import maestro.orchestra.DefineVariablesCommand
import maestro.orchestra.HideKeyboardCommand
import maestro.orchestra.ElementSelector
import maestro.orchestra.InputTextCommand
import maestro.orchestra.LaunchAppCommand
import maestro.orchestra.MaestroCommand
import maestro.orchestra.MaestroConfig
import maestro.orchestra.MaestroOnFlowComplete
import maestro.orchestra.Orchestra
import maestro.orchestra.RunFlowCommand
import maestro.orchestra.debug.CommandOutcome
import maestro.orchestra.debug.OrchestraListener
import maestro.orchestra.RetryCommand
import maestro.orchestra.ScrollUntilVisibleCommand
import maestro.orchestra.TapOnElementCommand
import maestro.orchestra.TapOnPointV2Command
import maestro.orchestra.SwipeCommand
import maestro.ScrollDirection
import kotlinx.coroutines.TimeoutCancellationException
import maestro.js.JsEngine
import maestro.js.GraalJsEngine
import maestro.orchestra.util.Env.withDefaultEnvVars
import maestro.orchestra.util.Env.withEnv
import maestro.orchestra.yaml.YamlCommandReader
import maestro.test.drivers.FakeDriver
import maestro.test.drivers.FakeDriver.Event
import maestro.test.drivers.FakeLayoutElement
import maestro.test.drivers.FakeLayoutElement.Bounds
import maestro.test.drivers.FakeTimer
import maestro.utils.MaestroTimer
import okio.Sink
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.awt.Color
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.measureTimeMillis
import javax.imageio.ImageIO

class IntegrationTest {

    val fakeTimer = FakeTimer()

    @BeforeEach
    fun setUp() {
        MaestroTimer.setTimerFunc(fakeTimer.timer())
    }

    @AfterEach
    internal fun tearDown() {
        File("028_env.mp4").delete()
        File("041_take_screenshot_with_filename.png").delete()
        File("099_screen_recording.mp4").delete()
        File("134_screenshots").delete()
        File("134_screenshots/filename.png").delete()
        File("135_recordings").delete()
        File("135_recordings/filename.mp4").delete()
        File("137_shard_device_env_vars_test-device_shard1_idx0.png").delete()
        File("138_take_cropped_screenshot_with_filename.png").delete()
    }

    @Test
    fun `Case 001 - Assert element visible by id`() {
        // Given
        val commands = readCommands("001_assert_visible_by_id")

        val driver = driver {
            element {
                id = "element_id"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertNoInteraction()
    }

    @Test
    fun `Case 002 - Assert element visible by text`() {
        // Given
        val commands = readCommands("002_assert_visible_by_text")

        val driver = driver {
            element {
                text = "Element Text"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertNoInteraction()
    }

    @Test
    fun `Case 003 - Assert element visible by size`() {
        // Given
        val commands = readCommands("003_assert_visible_by_size")

        val driver = driver {
            element {
                text = "Element Text"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertNoInteraction()
    }

    @Test
    fun `Case 004 - Assert visible - no element with id`() {
        // Given
        val commands = readCommands("004_assert_no_visible_element_with_id")

        val driver = driver {
            element {
                id = "another_id"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When & Then
        assertThrows<MaestroException.AssertionFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 005 - Assert visible - no element with text`() {
        // Given
        val commands = readCommands("005_assert_no_visible_element_with_text")

        val driver = driver {
            element {
                text = "Some other text"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When & Then
        assertThrows<MaestroException.AssertionFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 006 - Assert visible - no element with size`() {
        // Given
        val commands = readCommands("005_assert_no_visible_element_with_text")

        val driver = driver {
            element {
                text = "Some other text"
                bounds = Bounds(0, 0, 101, 101)
            }
        }

        // When & Then
        assertThrows<MaestroException.AssertionFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 007 - Assert element visible by size with tolerance`() {
        // Given
        val commands = readCommands("007_assert_visible_by_size_with_tolerance")

        val driver = driver {
            element {
                text = "Element Text"
                bounds = Bounds(0, 0, 101, 101)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertNoInteraction()
    }

    @Test
    fun `Case 008 - Tap on element - Do not retry by default if no UI change`() {
        // Given
        val commands = readCommands("008_tap_on_element")

        val driver = driver {
            element {
                text = "Primary button"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), expectedCount = 1)
    }

    @Test
    fun `Case 008 - Tap on element - Do not retry if view hierarchy changed`() {
        // Given
        val commands = readCommands("008_tap_on_element")

        val driver = driver {
            element {
                text = "Primary button"
                bounds = Bounds(0, 0, 100, 100)

                onClick = { element ->
                    element.text = "Updated text"
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), expectedCount = 1)
    }

    @Test
    fun `Case 008 - Tap on element - Do not retry if screenshot changed`() {
        // Given
        val commands = readCommands("008_tap_on_element")

        val driver = driver {
            element {
                text = "Primary button"
                bounds = Bounds(0, 0, 100, 100)

                onClick = { element ->
                    element.color = Color.RED
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), expectedCount = 1)
    }

    @Test
    fun `Case 009 - Skip optional elements`() {
        // Given
        val commands = readCommands("009_skip_optional_elements")

        val driver = driver {
            element {
                text = "Non Optional"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
    }

    @Test
    fun `Case 010 - Scroll`() {
        // Given
        val commands = readCommands("010_scroll")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Scroll)
    }

    @Test
    fun `Case 011 - Back press`() {
        // Given
        val commands = readCommands("011_back_press")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.BackPress)
    }

    @Test
    fun `Case 012 - Input text`() {
        // Given
        val commands = readCommands("012_input_text")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.InputText("Hello World"))
        driver.assertHasEvent(Event.InputText("user@example.com"))
        driver.assertCurrentTextInput("Hello Worlduser@example.com")
    }

    @Test
    fun `Case 013 - Launch app`() {
        // Given
        val commands = readCommands("013_launch_app")

        val driver = driver {
        }
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.StopApp("com.example.app"),
                Event.LaunchApp("com.example.app")
            )
        )
    }

    @Test
    fun `Case 014 - Tap on point`() {
        // Given
        val commands = readCommands("014_tap_on_point")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(100, 200)))
    }

    @Test
    fun `Case 015 - Tap on element relative position`() {
        // Given
        val commands = readCommands("015_element_relative_position")

        val driver = driver {
            element {
                text = "Top Left"
                bounds = Bounds(0, 100, 100, 200)
            }
            element {
                text = "Top"
                bounds = Bounds(100, 100, 200, 200)
            }
            element {
                text = "Top Right"
                bounds = Bounds(200, 100, 300, 200)
            }
            element {
                text = "Left"
                bounds = Bounds(0, 200, 100, 300)
            }
            element {
                text = "Middle"
                bounds = Bounds(100, 200, 200, 300)
            }
            element {
                text = "Right"
                bounds = Bounds(200, 200, 300, 300)
            }
            element {
                text = "Bottom Left"
                bounds = Bounds(0, 300, 100, 400)
            }
            element {
                text = "Bottom"
                bounds = Bounds(100, 300, 200, 400)
            }
            element {
                text = "Bottom Right"
                bounds = Bounds(200, 300, 300, 400)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.Tap(Point(150, 150)), // Top
                Event.Tap(Point(150, 350)), // Bottom
                Event.Tap(Point(50, 250)), // Left
                Event.Tap(Point(250, 250)), // Right
                Event.Tap(Point(50, 150)), // Top Left
                Event.Tap(Point(250, 150)), // Top Right
                Event.Tap(Point(50, 350)), // Bottom Left
                Event.Tap(Point(250, 350)), // Bottom Right
            )
        )
    }

    @Test
    fun `Case 016 - Multiline text`() {
        // Given
        val commands = readCommands("016_multiline_text")

        val driver = driver {
            element {
                text = "Hello World\nHere is a second line"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(50, 50)))
    }

    @Test
    fun `Case 017 - Swipe`() {
        // Given
        val commands = readCommands("017_swipe")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Swipe(start = Point(100, 500), End = Point(100, 200), durationMs = 3000))
    }

    @Test
    fun `Case 018 - Contains child`() {
        // Given
        val commands = readCommands("018_contains_child")

        val driver = driver {
            element {
                bounds = Bounds(0, 0, 200, 200)

                element {
                    text = "Child"
                    bounds = Bounds(0, 0, 100, 100)
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(100, 100)))
    }

    @Test
    fun `Case 139 - containsChild with relative selectors and transient hierarchy changes`() {
        // Given: a nested layout with containsChild + relative selectors (below, above)
        // A mutating text sibling inside level-1 simulates transient Android accessibility
        // attribute changes between hierarchy fetches (e.g. focused state, drawingOrder, etc.)
        val commands = readCommands("139_contains_child_with_relative_position")

        var callCount = 0
        val driver = driver {
            // Reference element for "below" check
            element {
                text = "top side"
                bounds = Bounds(100, 50, 200, 80)
            }
            // Reference element for "above" check
            element {
                text = "bottom side"
                bounds = Bounds(100, 500, 200, 530)
            }
            // level-0 container
            element {
                id = "level-0"
                bounds = Bounds(50, 100, 300, 450)

                // level-1 container: below "top side" (y=120 > y=50) and above "bottom side" (y=120 < y=500)
                element {
                    id = "level-1"
                    bounds = Bounds(70, 120, 280, 430)

                    // level-2 (stable — no mutating attributes)
                    element {
                        id = "level-2"
                        bounds = Bounds(90, 140, 260, 410)
                    }

                    // Sibling with transient text — simulates real Android hierarchy
                    // where attributes like focused/drawingOrder change between dumps.
                    // This causes level-1's TreeNode subtree to differ across hierarchy
                    // fetches, breaking containsChild's cross-hierarchy equality check.
                    element {
                        mutatingText = { "transient_${callCount++}" }
                        bounds = Bounds(90, 140, 200, 170)
                    }
                }
            }
        }

        // When / Then: This SHOULD pass — all elements exist, all position checks are valid.
        // The bug: containsChild eagerly captures a TreeNode from one hierarchy fetch, then
        // compares it via data class equals against nodes from a later fetch. The mutating
        // sibling changes level-1's subtree, so the deep structural equality fails.
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }
    }

    @Test
    fun `Case 019 - Do not wait until visible`() {
        // Given
        val commands = readCommands("019_dont_wait_for_visibility")

        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
            }
            element {
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(50, 50)))
        fakeTimer.assertNoEvent(MaestroTimer.Reason.WAIT_UNTIL_VISIBLE)
    }

    @Test
    fun `Case 020 - Parse config`() {
        // When
        val commands = readCommands("020_parse_config")

        // Then
        assertThat(commands).isEqualTo(
            listOf(
                MaestroCommand(
                    DefineVariablesCommand(
                        env = mapOf(
                            "MAESTRO_FILENAME" to "020_parse_config",
                            "MAESTRO_SHARD_ID" to "1",
                            "MAESTRO_SHARD_INDEX" to "0",
                        )
                    )
                ),
                MaestroCommand(
                    ApplyConfigurationCommand(
                        config = MaestroConfig(
                            appId = "com.example.app"
                        )
                    )
                ),
                MaestroCommand(
                    LaunchAppCommand(
                        appId = "com.example.app"
                    )
                )
            )
        )
    }

    @Test
    fun `Case 021 - Launch app with clear state`() {
        // Given
        val commands = readCommands("021_launch_app_with_clear_state")

        val driver = driver {
        }
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.ClearState("com.example.app"))
        driver.assertHasEvent(Event.LaunchApp("com.example.app"))
    }

    @Test
    fun `Case 022 - Launch app that is not installed`() {
        // Given
        val commands = readCommands("022_launch_app_that_is_not_installed")

        val driver = driver {
        }

        // When & Then
        assertThrows<MaestroException.UnableToLaunchApp> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 025 - Tap on element relative position using shortcut`() {
        // Given
        val commands = readCommands("025_element_relative_position_shortcut")

        val driver = driver {
            element {
                text = "Top Left"
                bounds = Bounds(0, 100, 100, 200)
            }
            element {
                text = "Top"
                bounds = Bounds(100, 100, 200, 200)
            }
            element {
                text = "Top Right"
                bounds = Bounds(200, 100, 300, 200)
            }
            element {
                text = "Left"
                bounds = Bounds(0, 200, 100, 300)
            }
            element {
                text = "Middle"
                bounds = Bounds(100, 200, 200, 300)
            }
            element {
                text = "Right"
                bounds = Bounds(200, 200, 300, 300)
            }
            element {
                text = "Bottom Left"
                bounds = Bounds(0, 300, 100, 400)
            }
            element {
                text = "Bottom"
                bounds = Bounds(100, 300, 200, 400)
            }
            element {
                text = "Bottom Right"
                bounds = Bounds(200, 300, 300, 400)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.Tap(Point(150, 150)), // Top
                Event.Tap(Point(150, 350)), // Bottom
                Event.Tap(Point(50, 250)), // Left
                Event.Tap(Point(250, 250)), // Right
                Event.Tap(Point(50, 150)), // Top Left
                Event.Tap(Point(250, 150)), // Top Right
                Event.Tap(Point(50, 350)), // Bottom Left
                Event.Tap(Point(250, 350)), // Bottom Right
            )
        )
    }

    @Test
    fun `Case 026 - Assert not visible - no element with id`() {
        // Given
        val commands = readCommands("026_assert_not_visible")

        val driver = driver {
            element {
                id = "another_id"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
    }

    @Test
    fun `Case 026 - Assert not visible - element with id is present`() {
        // Given
        val commands = readCommands("026_assert_not_visible")

        val driver = driver {
            element {
                id = "element_id"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When & Then
        assertThrows<MaestroException.AssertionFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 027 - Open link`() {
        // Given
        val commands = readCommands("027_open_link")

        val driver = driver {}

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.OpenLink("https://example.com")
            )
        )
    }

    @Test
    fun `Case 028 - Env`() {
        // Given
        val commands = readCommands("028_env") {
            mapOf(
                "APP_ID" to "com.example.app",
                "BUTTON_ID" to "button_id",
                "BUTTON_TEXT" to "button_text",
                "PASSWORD" to "testPassword",
                "NON_EXISTENT_TEXT" to "nonExistentText",
                "NON_EXISTENT_ID" to "nonExistentId",
                "URL" to "secretUrl",
                "LAT" to "37.82778",
                "LNG" to "-122.48167",
            )
        }

        val driver = driver {

            element {
                id = "button_id"
                text = "button_text"
                bounds = Bounds(0, 0, 100, 100)
            }

        }
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.LaunchApp(appId = "com.example.app"),
                Event.Tap(Point(50, 50)),
                Event.Tap(Point(50, 50)),
                Event.InputText("\${PASSWORD} is testPassword"),
                Event.OpenLink("https://example.com/secretUrl"),
                Event.SetLocation(latitude = 37.82778, longitude = -122.48167),
                Event.StartRecording,
            )
        )
        assert(File("028_env.mp4").exists())
    }

    @Test
    fun `Case 029 - Long press on element`() {
        // Given
        val commands = readCommands("029_long_press_on_element")

        val driver = driver {
            element {
                text = "Primary button"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.LongPress(Point(50, 50)))
    }

    @Test
    fun `Case 030 - Long press on point`() {
        // Given
        val commands = readCommands("030_long_press_on_point")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.LongPress(Point(100, 200)))
    }

    @Test
    fun `Case 031 - Traits`() {
        // Given
        val commands = readCommands("031_traits")

        val driver = driver {
            element {
                text = "Text"
                bounds = Bounds(0, 0, 200, 100)
            }
            element {
                text = "Square"
                bounds = Bounds(0, 100, 100, 200)
            }
            element {
                text = String(CharArray(500))   // Long text
                bounds = Bounds(0, 200, 200, 400)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.Tap(Point(100, 50)),  // Text
                Event.Tap(Point(50, 150)),  // Square
                Event.Tap(Point(100, 300)),  // Long text
            )
        )
    }

    @Test
    fun `Case 032 - Element index`() {
        // Given
        val commands = readCommands("032_element_index")

        val driver = driver {
            element {
                text = "Item 2"
                bounds = Bounds(0, 200, 100, 300)
            }
            element {
                text = "Item 1"
                bounds = Bounds(0, 100, 100, 200)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.Tap(Point(50, 150)),  // Item 1
                Event.Tap(Point(50, 250)),  // Item 2
            )
        )
    }

    @Test
    fun `Case 033 - Text with number`() {
        // Given
        val commands = readCommands("033_int_text")

        val driver = driver {
            element {
                text = "2022"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(50, 50)))
    }

    @Test
    fun `Case 034 - Press key`() {
        // Given
        val commands = readCommands("034_press_key")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(Event.PressKey(KeyCode.ENTER))
        driver.assertHasEvent(Event.PressKey(KeyCode.BACKSPACE))
        driver.assertHasEvent(Event.PressKey(KeyCode.HOME))
        driver.assertHasEvent(Event.PressKey(KeyCode.BACK))
        driver.assertHasEvent(Event.PressKey(KeyCode.VOLUME_UP))
        driver.assertHasEvent(Event.PressKey(KeyCode.VOLUME_DOWN))
        driver.assertHasEvent(Event.PressKey(KeyCode.LOCK))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_UP))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_DOWN))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_LEFT))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_RIGHT))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_CENTER))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_PLAY_PAUSE))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_STOP))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_NEXT))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_PREVIOUS))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_REWIND))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_FAST_FORWARD))
        driver.assertHasEvent(Event.PressKey(KeyCode.POWER))
        driver.assertHasEvent(Event.PressKey(KeyCode.TAB))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_SYSTEM_NAVIGATION_UP))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_SYSTEM_NAVIGATION_DOWN))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_BUTTON_A))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_BUTTON_B))
        driver.assertHasEvent(Event.PressKey(KeyCode.REMOTE_MENU))
        driver.assertHasEvent(Event.PressKey(KeyCode.TV_INPUT))
        driver.assertHasEvent(Event.PressKey(KeyCode.TV_INPUT_HDMI_1))
        driver.assertHasEvent(Event.PressKey(KeyCode.TV_INPUT_HDMI_2))
        driver.assertHasEvent(Event.PressKey(KeyCode.TV_INPUT_HDMI_3))
    }

    @Test
    fun `Case 035 - Ignore duplicates when refreshing item position`() {
        // Given
        val commands = readCommands("035_refresh_position_ignore_duplicates")

        val driver = driver {

            element {
                id = "icon"
                bounds = Bounds(0, 0, 100, 100)
            }

            element {
                text = "Item"
                bounds = Bounds(0, 100, 100, 200)
            }

            element {
                id = "icon"
                bounds = Bounds(0, 200, 100, 300)
            }

        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(Event.Tap(Point(50, 250)))
    }

    @Test
    fun `Case 036 - Erase text with numbers`() {
        // Given
        val commands = readCommands("036_erase_text")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertCurrentTextInput("Hello")
    }

    @Test
    fun `Case 037 - Unicode input is supported`() {
        // Given
        val commands = readCommands("037_unicode_input")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertCurrentTextInput(
            "Tést inpütمرحبا بالعالم你好世界こんにちは世界안녕하세요Hello 👋 World 🌍Mixed مرحبا 你好"
        )
    }

    @Test
    fun `Case 038 - Partial id matching`() {
        // Given
        val commands = readCommands("038_partial_id")

        val driver = driver {
            element {
                id = "com.google.android.inputmethod.latin:id/another_keyboard_area"
                bounds = Bounds(0, 0, 100, 100)
            }

            element {
                id = "com.google.android.inputmethod.latin:id/keyboard_area"
                bounds = Bounds(0, 100, 100, 200)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.Tap(Point(50, 150)),
                Event.Tap(Point(50, 50)),
            )
        )
    }

    @Test
    fun `Case 039 - Hide keyboard`() {
        // Given
        val commands = readCommands("039_hide_keyboard")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.HideKeyboard,
            )
        )
    }

    @Test
    fun `Case 040 - Escape regex characters`() {
        // Given
        val commands = readCommands("040_escape_regex")

        val driver = driver {
            element {
                text = "+123456"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(Event.Tap(Point(50, 50)))
    }

    @Test
    fun `Case 041 - Take screenshot`() {
        // Given
        val commands = readCommands("041_take_screenshot")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.TakeScreenshot,
            )
        )
        assert(File("041_take_screenshot_with_filename.png").exists())
    }

    @Test
    fun `Case 042 - Extended waitUntil`() {
        // Given
        val commands = readCommands("042_extended_wait")

        val driver = driver {
            element {
                text = "Item"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertNoInteraction()
    }

    @Test
    fun `Case 042 - Extended waitUntil - element not found`() {
        // Given
        val commands = readCommands("042_extended_wait")

        val driver = driver {
        }

        // When running flow - throw an exception
        assertThrows<MaestroException.AssertionFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 043 - Stop app`() {
        // Given
        val commands = readCommands("043_stop_app")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.StopApp("com.example.app"))
        driver.assertHasEvent(Event.StopApp("another.app"))
    }

    @Test
    fun `Case 044 - Clear state`() {
        // Given
        val commands = readCommands("044_clear_state")

        val driver = driver {
        }

        driver.addInstalledApp("com.example.app")
        driver.addInstalledApp("another.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.ClearState("com.example.app"))
        driver.assertHasEvent(Event.ClearState("another.app"))
    }

    @Test
    fun `Case 045 - Clear keychain`() {
        // Given
        val commands = readCommands("045_clear_keychain")

        val driver = driver {
        }

        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.ClearKeychain,
                Event.ClearKeychain,
                Event.LaunchApp("com.example.app"),
            )
        )
    }

    @Test
    fun `Case 046 - Run flow`() {
        // Given
        val commands = readCommands("046_run_flow")

        val driver = driver {
            element {
                text = "Primary button"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        driver.addInstalledApp("com.example.app")
        driver.addInstalledApp("com.other.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.LaunchApp("com.example.app"),
                Event.Tap(Point(50, 50)),
            )
        )
    }

    @Test
    fun `Case 047 - Nested run flow`() {
        // Given
        val commands = readCommands("047_run_flow_nested")

        val driver = driver {
            element {
                text = "Primary button"
                bounds = Bounds(0, 0, 100, 100)
            }
            element {
                text = "Secondary button"
                bounds = Bounds(0, 0, 200, 200)
            }
        }

        driver.addInstalledApp("com.example.app")
        driver.addInstalledApp("com.other.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.LaunchApp("com.example.app"),
                Event.Tap(Point(50, 50)),
                Event.Tap(Point(100, 100)),
            )
        )
    }

    @Test
    fun `Case 048 - tapOn prioritises clickable elements`() {
        // Given
        val commands = readCommands("048_tapOn_clickable")

        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
            }
            element {
                text = "Button"
                bounds = Bounds(0, 0, 200, 200)
                clickable = true

                onClick = {
                    text = "Clicked"
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.Tap(Point(100, 100)),
            )
        )
    }

    @Test
    fun `Case 049 - Run flow conditionally`() {
        // Given
        val commands = readCommands("049_run_flow_conditionally") {
            mapOf(
                "NOT_CLICKED" to "Not Clicked"
            )
        }

        val driver = driver {
            val indicator = element {
                text = "Not Clicked"
                bounds = Bounds(0, 100, 0, 200)
            }

            element {
                text = "button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                    indicator.text = "Clicked"
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), 1)
    }

    @Test
    fun `Case 051 - Set location`() {
        // Given
        val commands = readCommands("051_set_location")

        val driver = driver {
        }

        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.LaunchApp("com.example.app"),
                Event.SetLocation(12.5266, 78.2150),
            )
        )
    }

    @Test
    fun `Case 052 - Input random`() {
        // Given
        val commands = readCommands("052_text_random")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertAllEvent(condition = {
            ((it as? Event.InputText?)?.text?.length ?: -1) >= 5
        })
        driver.assertAnyEvent(condition = {
            val number = try {
                (it as? Event.InputText?)?.text?.toInt() ?: -1
            } catch (e: NumberFormatException) {
                -1
            }
            number in 10000..99999
        })

        driver.assertAnyEvent(condition = {
            val text = (it as? Event.InputText?)?.text ?: ""
            text.contains("@")
        })

        driver.assertAnyEvent(condition = {
            val text = (it as? Event.InputText?)?.text ?: ""
            text.contains(" ")
        })
    }

    @Test
    fun `Case 053 - Repeat N times`() {
        // Given
        val commands = readCommands("053_repeat_times")

        var counter = 0
        val driver = driver {

            val indicator = element {
                text = counter.toString()
                bounds = Bounds(0, 100, 100, 200)
            }

            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                    counter++
                    indicator.text = counter.toString()
                }
            }

        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.Tap(Point(50, 50)),
                Event.Tap(Point(50, 50)),
                Event.Tap(Point(50, 50)),
                Event.Tap(Point(50, 50)),
                Event.Tap(Point(50, 50)),
                Event.Tap(Point(50, 50)),
            )
        )
    }

    @Test
    fun `Case 054 - Enabled state`() {
        // Given
        val commands = readCommands("054_enabled")

        val driver = driver {

            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                    enabled = false
                }
            }

        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEventCount(
            Event.Tap(Point(50, 50)),
            1
        )
    }

    @Test
    fun `Case 055 - Tap on element - Compare regex`() {
        // Given
        val commands = readCommands("055_compare_regex")

        val driver = driver {
            element {
                text = "(Secondary button)"
                bounds = Bounds(0, 100, 100, 200)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(50, 150)))
    }

    @Test
    fun `Case 056 - Ignore an error in Orchestra`() {
        // Given
        val commands = readCommands("056_ignore_error")

        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 100, 100, 200)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(
                    maestro = it,
                    onCommandFailed = { _, command, _ ->
                        if (command.tapOnElement?.selector?.textRegex == "Non existent text") {
                            Orchestra.ErrorResolution.CONTINUE
                        } else {
                            Orchestra.ErrorResolution.FAIL
                        }
                    },
                ).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(50, 150)))
    }

    @Test
    fun `Case 057 - Pass inner env variables to runFlow`() {
        // Given
        val commands = readCommands("057_runFlow_env") {
            mapOf(
                "OUTER_ENV" to "Outer Parameter"
            )
        }

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.InputText("Inner Parameter"))
        driver.assertHasEvent(Event.InputText("Outer Parameter"))
        driver.assertHasEvent(Event.InputText("Overridden Parameter"))
    }

    @Test
    fun `Case 058 - Inline env parameters`() {
        // Given
        val commands = readCommands("058_inline_env")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.InputText("Inline Parameter"))
        driver.assertHasEvent(Event.InputText("Overridden Parameter"))
    }

    @Test
    fun `Case 059 - Do a directional swipe command`() {
        // given
        val commands = readCommands("059_directional_swipe_command")
        val driver = driver { }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertHasEvent(Event.SwipeWithDirection(SwipeDirection.RIGHT, 500))
    }

    @Test
    fun `Case 060 - Pass env param to an env param`() {
        // given
        val commands = readCommands("060_pass_env_to_env") {
            mapOf(
                "PARAM" to "Value"
            )
        }
        val driver = driver { }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEventCount(Event.InputText("Value"), expectedCount = 3)
    }

    @Test
    fun `Case 061 - Launch app without stopping it`() {
        // given
        val commands = readCommands("061_launchApp_withoutStopping")
        val driver = driver { }
        driver.addInstalledApp("com.example.app")

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEvents(
            listOf(
                Event.LaunchApp("com.example.app"),
            )
        )
    }

    @Test
    fun `Case 062 - Copy paste text`() {

        // Given
        val commands = readCommands("062_copy_paste_text")

        val myCopiedText = "Some text to copy"

        val driver = driver {
            element {
                id = "com.google.android.inputmethod.latin:id/myId"
                text = myCopiedText
                bounds = Bounds(0, 100, 100, 200)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertCurrentTextInput(myCopiedText)
    }

    @Test
    fun `Case 063 - Javascript injection`() {
        // given
        val commands = readCommands("063_js_injection")
        val driver = driver { }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEvents(
            listOf(
                Event.InputText("1"),
                Event.InputText("2"),
                Event.InputText("12"),
                Event.InputText("3"),
                Event.InputText("\${A} \${B} 1 2"),
            )
        )
    }

    @Test
    fun `Case 064 - Javascript files`() {
        // given
        val commands = readCommands("064_js_files")
        val driver = driver { }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEvents(
            listOf(
                Event.InputText("Main"),
                Event.InputText("Sub"),
                Event.InputText("Sub"),
                Event.InputText("Main"),
                Event.InputText("Sub"),
                Event.InputText("064_js_files"),
                Event.InputText("Hello, Input Parameter!"),
                Event.InputText("Hello, Evaluated Parameter!"),
                Event.InputText("064_js_files"),
            )
        )
    }

    @Test
    fun `Case 065 - When True condition`() {
        // given
        val commands = readCommands("065_when_true")
        val driver = driver { }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEvents(
            listOf(
                Event.InputText("True"),
                Event.InputText("String"),
                Event.InputText("Positive Int"),
                Event.InputText("Object"),
                Event.InputText("Array"),
            )
        )
    }

    @Test
    fun `Case 066 - Copy text into JS variable`() {
        // Given
        val commands = readCommands("066_copyText_jsVar")

        val myCopiedText = "Maestro"

        val driver = driver {
            element {
                id = "Field"
                text = myCopiedText
                bounds = Bounds(0, 100, 100, 200)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.InputText("Hello, Maestro"),
            )
        )
    }

    @Test
    fun `Case 067 - Assert True - Pass`() {
        // Given
        val commands = readCommands("067_assertTrue_pass")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
    }

    @Test
    fun `Case 067 - Assert True - Fail`() {
        // Given
        val commands = readCommands("067_assertTrue_fail")

        val driver = driver {
        }

        // Then
        assertThrows<MaestroException.AssertionFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 068 - Erase all text`() {
        // given
        val commands = readCommands("068_erase_all_text")
        val driver = driver {
        }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        driver.assertCurrentTextInput("")
    }

    @Test
    fun `Case 069 - Wait for animation to end`() {
        // given
        val commands = readCommands("069_wait_for_animation_to_end")
        val driver = driver {
        }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.TakeScreenshot,
                Event.TakeScreenshot
            )
        )
    }

    @Test
    fun `Case 070 - Evaluate JS inline`() {
        // Given
        val commands = readCommands("070_evalScript")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.InputText("2"),
                Event.InputText("Result is: 2"),
            )
        )
    }

    @Test
    fun `Case 071 - Tap on relative point`() {
        // Given
        val commands = readCommands("071_tapOnRelativePoint")

        val driver = driver {
        }

        val deviceInfo = driver.deviceInfo()

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.Tap(Point(0, 0)),
                Event.Tap(Point(deviceInfo.widthGrid, deviceInfo.heightGrid)),
                Event.Tap(Point(deviceInfo.widthGrid / 2, deviceInfo.heightGrid / 2)),
                Event.Tap(Point(deviceInfo.widthGrid / 4, deviceInfo.heightGrid / 4)),
                Event.Tap(Point(deviceInfo.widthGrid / 4, deviceInfo.heightGrid / 4)),
            )
        )
    }

    @Test
    fun `Case 072 - Assert element visible by id`() {
        // Given
        val commands = readCommands("072_searchDepthFirst")

        val driver = driver {
            element {
                text = "Element"
                bounds = Bounds(0, 0, 100, 100)

                element {
                    text = "Element"
                    bounds = Bounds(0, 0, 50, 50)
                }
            }

            element {
                text = "Element"
                bounds = Bounds(0, 100, 100, 200)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(25, 25)))
    }

    @Test
    fun `Case 073 - Handle linebreaks`() {
        // Given
        val commands = readCommands("073_handle_linebreaks")

        val driver = driver {
            val indicator = element {
                text = "Indicator"
                bounds = Bounds(0, 100, 100, 100)
            }

            element {
                text = "Hello\nWorld"
                bounds = Bounds(0, 0, 100, 100)

                onClick = {
                    indicator.text += "!"
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), expectedCount = 2)
    }

    @Test
    fun `Case 074 - Directional swipe on elements`() {
        // given
        val commands = readCommands("074_directional_swipe_element")
        val elementBounds = Bounds(0, 100, 100, 100)
        val driver = driver {
            element {
                text = "swiping element"
                bounds = elementBounds
            }
        }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertHasEvent(
            Event.SwipeElementWithDirection(
                Point(50, 100),
                SwipeDirection.RIGHT,
                400
            )
        )
    }

    @Test
    fun `Case 075 - Repeat while`() {
        // Given
        val commands = readCommands("075_repeat_while")
        val driver = driver {
            var counter = 0

            val counterView = element {
                text = "Value 0"
                bounds = Bounds(0, 100, 100, 100)
            }

            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                    counter++
                    counterView.text = "Value $counter"
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failures

        driver.assertEventCount(
            Event.Tap(Point(50, 50)),
            expectedCount = 3
        )
    }

    @Test
    fun `Case 076 - Optional assertion`() {
        // Given
        val commands = readCommands("076_optional_assertion")

        val driver = driver {
            // No elements
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
    }

    @Test
    fun `Case 077 - Env special characters`() {
        // Given
        val commands = readCommands("077_env_special_characters") {
            mapOf(
                "OUTER" to "!@#\$&*()_+{}|:\"<>?[]\\\\;',./"
            )
        }

        val driver = driver {
            // No elements
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.InputText("!@#\$&*()_+{}|:\"<>?[]\\\\;',./"),
                Event.InputText("!@#\$&*()_+{}|:\"<>?[]\\\\;',./"),
            )
        )
    }

    @Test
    fun `Case 078 - Swipe with relative coordinates`() {
        // given
        val commands = readCommands("078_swipe_relative")
        val driver = driver {
        }
        val deviceInfo = driver.deviceInfo()

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        val expectedStart = Point(deviceInfo.widthGrid / 2, deviceInfo.heightGrid * 30 / 100)
        val expectedEnd = Point(deviceInfo.widthGrid / 2, deviceInfo.heightGrid * 60 / 100)
        driver.assertHasEvent(
            Event.Swipe(start = expectedStart, End = expectedEnd, durationMs = 3000)
        )
    }

    @Test
    fun `Case 079 - Scroll until view is visible - no view`() {
        // Given
        val commands = readCommands("079_scroll_until_visible")

        // No view
        val driver = driver {
            // No elements
        }

        // Then fail
        assertThrows<MaestroException.ElementNotFound> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 079-2 - Scroll until view is visible - with view`() {
        // Given
        val commands = readCommands("079_scroll_until_visible")
        val info = driver { }.deviceInfo()

        val elementBounds = Bounds(0, 0 + info.heightGrid, 100, 100 + info.heightGrid)
        val driver = driver {
            element {
                text = "Test"
                bounds = elementBounds
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                assertThat(orchestra(it).runFlow(commands).success).isTrue()
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.SwipeElementWithDirection(Point(270, 480), SwipeDirection.UP, 1),
            )
        )
    }

    @Test
    fun `Case 080 - Hierarchy pruning assert visible`() {
        // Given
        val commands = readCommands("080_hierarchy_pruning_assert_visible")

        val info = driver {}.deviceInfo()

        val driver = driver {
            element {
                id = "root"
                bounds = Bounds(0, 0, 500, 500)

                element {
                    id = "visible_1"
                    bounds = Bounds(0, 0, 100, 100)
                }

                element {
                    id = "visible_2"
                    bounds = Bounds(info.widthGrid - 50, 0, info.widthGrid + 100, 100)
                }

                element {
                    id = "visible_3"
                    bounds = Bounds(0, info.heightGrid - 50, 100, info.heightGrid + 100)
                }

                element {
                    id = "visible_4"
                    bounds = Bounds(-100, -100, info.widthGrid + 200, info.heightGrid + 200)
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertNoInteraction()
    }

    @Test
    fun `Case 081 - Hierarchy pruning assert not visible`() {
        // Given
        val commands = readCommands("081_hierarchy_pruning_assert_not_visible")

        val info = driver {}.deviceInfo()

        val driver = driver {
            element {
                id = "root"
                bounds = Bounds(0, 0, 500, 500)

                element {
                    id = "not_visible_1"
                    bounds = Bounds(-100, -100, 0, 0)
                }

                element {
                    id = "not_visible_2"
                    bounds = Bounds(info.widthGrid, 0, info.widthGrid + 100, 100)
                }

                element {
                    id = "not_visible_3"
                    bounds = Bounds(0, info.heightGrid, 100, info.heightGrid + 100)
                }

                element {
                    id = "not_visible_4"
                    bounds = Bounds(0, info.heightGrid - 10, 100, info.heightGrid + 100)
                }
            }
        }

        // When & Then
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertNoInteraction()
    }

    @Test
    fun `Case 082 - Repeat while true`() {
        // Given
        val commands = readCommands("082_repeat_while_true")
        val driver = driver {
            var counter = 0

            val counterView = element {
                text = "Value 0"
                bounds = Bounds(0, 100, 100, 100)
            }

            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                    counter++
                    counterView.text = "Value $counter"
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failures
        driver.assertEventCount(
            Event.Tap(Point(50, 50)),
            expectedCount = 3
        )
    }

    @Test
    fun `Case 083 - Assert on properties`() {
        // Given
        val commands = readCommands("083_assert_properties")

        val driver = driver {
            val field = element {
                text = "Field"
                checked = true
                selected = true
                focused = true
                bounds = Bounds.ofSize(width = 100, height = 100)
            }

            element {
                text = "Flip"
                bounds = Bounds.ofSize(width = 100, height = 100)
                    .translate(y = 100)
                onClick = {
                    field.checked = field.checked?.not()
                    field.selected = field.selected?.not()
                    field.enabled = field.enabled?.not()
                    field.focused = field.focused?.not()
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.Tap(Point(50, 150)))
    }

    @Test
    fun `Case 084 - Open Browser`() {
        // given
        val commands = readCommands("084_open_browser")

        val driver = driver {}

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEvents(
            listOf(
                Event.OpenBrowser("https://example.com")
            )
        )
    }

    @Test
    fun `Case 085 - Open link with auto verify`() {
        // Given
        val commands = readCommands("085_open_link_auto_verify")

        val driver = driver {}

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.OpenLink("https://example.com", autoLink = true)
            )
        )
    }

    @Test
    fun `Case 086 - launchApp sets all permissions to allow`() {
        // Given
        val commands = readCommands("086_launchApp_sets_all_permissions_to_allow")
        val driver = driver {}
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.SetPermissions("com.example.app", mapOf("all" to "allow")),
                Event.LaunchApp("com.example.app"),
            )
        )
    }

    @Test
    fun `Case 087 - launchApp with all permissions to deny`() {
        // Given
        val commands = readCommands("087_launchApp_with_all_permissions_to_deny")
        val driver = driver {}
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.SetPermissions("com.example.app", mapOf("all" to "deny")),
                Event.LaunchApp("com.example.app"),
            )
        )
    }

    @Test
    fun `Case 088 - launchApp with all permissions to deny and notification to allow`() {
        // Given
        val commands = readCommands("088_launchApp_with_all_permissions_to_deny_and_notification_to_allow")
        val driver = driver {}
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.SetPermissions("com.example.app", mapOf("all" to "deny", "notifications" to "allow")),
                Event.LaunchApp("com.example.app"),
            )
        )
    }

    @Test
    fun `Case 089 - launchApp with SMS permissions`() {
        // Given
        val commands = readCommands("089_launchApp_with_sms_permission_group_to_allow")
        val driver = driver {}
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.SetPermissions("com.example.app", mapOf("sms" to "allow")),
                Event.LaunchApp("com.example.app"),
            )
        )
    }

    @Test
    fun `Case 090 - Travel`() {
        // Given
        val commands = readCommands("090_travel")
        val driver = driver {}
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.SetLocation(0.0, 0.0),
                Event.SetLocation(0.1, 0.0),
                Event.SetLocation(0.1, 0.1),
                Event.SetLocation(0.0, 0.1),
            )
        )
    }

    @Test
    fun `Case 091 - Assert visible by index`() {
        // Given
        val commands = readCommands("091_assert_visible_by_index")
        val driver = driver {

            element {
                text = "Item"
                bounds = Bounds.ofSize(100, 100)
            }

            element {
                text = "Item"
                bounds = Bounds.ofSize(100, 100)
                    .translate(y = 100)
            }

        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No failures
    }

    @Test
    fun `Case 092 - Log messages`() {
        // Given
        val commands = readCommands("092_log_messages")
        val driver = driver {
        }

        val receivedLogs = mutableListOf<String>()

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(
                    it,
                    onCommandMetadataUpdate = { _, metadata ->
                        receivedLogs += metadata.logMessages
                    }
                ).runFlow(commands)
            }
        }

        // Then
        assertThat(receivedLogs).containsExactly(
            "Log from evalScript",
            "Log from runScript",
        ).inOrder()
    }

    @Test
    fun `Case 093 - JS default values`() {
        // Given
        val commands = readCommands("093_js_default_value")
        val driver = driver {
        }
        driver.addInstalledApp("com.example.default")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(Event.LaunchApp("com.example.default"))
    }

    @Test
    fun `Case 094 - Subflow with inlined commands`() {
        // Given
        val commands = readCommands("094_runFlow_inline")
        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(Event.InputText("Inner Parameter"))
    }

    @Test
    fun `Case 095 - Launch arguments`() {
        // Given
        val commands = readCommands("095_launch_arguments")
        val driver = driver {
        }
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(
            Event.LaunchApp(
                appId = "com.example.app",
                launchArguments = mapOf(
                    "argumentA" to true,
                    "argumentB" to 4,
                    "argumentC" to 4.0,
                    "argumentD" to "Hello String Value true"
                )
            )
        )
    }

    @Test
    fun `Case 096 - platform condition`() {
        // Given
        val commands = readCommands("096_platform_condition")
        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(Event.InputText("Hello iOS"))
        driver.assertHasEvent(Event.InputText("Hello ios"))
        driver.assertNoEvent(Event.InputText("Hello Android"))
    }

    @Test
    fun `Case 097 - Contains descendants`() {
        // Given
        val commands = readCommands("097_contains_descendants")

        val driver = driver {
            element {
                id = "id1"
                bounds = Bounds(0, 0, 200, 200)

                element {
                    bounds = Bounds(0, 0, 200, 200)
                    element {
                        id = "id2"
                        bounds = Bounds(0, 0, 200, 200)
                        element {
                            text = "Child 1"
                            bounds = Bounds(0, 0, 100, 50)
                        }
                    }
                    element {
                        text = "Child 2"
                        bounds = Bounds(0, 0, 100, 100)
                        enabled = false
                    }
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failures
        driver.assertNoInteraction()
    }

    @Test
    fun `Case 098a - Execute Javascript conditionally`() {
        // Given
        val commands = readCommands("098_runscript_conditionals")

        val driver = driver {
            element {
                text = "Click me"
                bounds = Bounds(0, 0, 100, 100)
                onClick = { element ->
                    element.text = "Clicked"
                }
            }
        }

        val receivedLogs = mutableListOf<String>()

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(
                    it,
                    onCommandMetadataUpdate = { _, metadata ->
                        receivedLogs += metadata.logMessages
                        metadata.labeledCommand?.let { receivedLogs.add(it) }
                    }
                ).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), 1)
        // Then
        assertThat(receivedLogs).containsExactly(
            "Log from runScript",
        ).inOrder()
    }

    @Test
    fun `Case 098b - Execute conditions eagerly`() {
        // Given
        val commands = readCommands("098_runscript_conditionals_eager")

        // 'Click me' is not present in the view hierarchy
        val driver = driver {}

        val receivedLogs = mutableListOf<String>()

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(
                    maestro = it,
                    onCommandMetadataUpdate = { _, metadata ->
                        receivedLogs += metadata.logMessages
                    }
                ).runFlow(commands)
            }
        }

        // Then
        // test completes
        driver.assertEvents(emptyList())
        // and script did not run
        assertThat(receivedLogs).isEmpty()
    }

    @Test
    fun `Case 156 - A startRecording whose driver fails to start leaves no recording behind`(@TempDir artifactsDir: Path) {
        // Given
        val commands = readCommands("156_screen_recording_start_fails")

        val driver = object : FakeDriver() {
            override fun startScreenRecording(out: Sink): ScreenRecording =
                throw IllegalStateException("emulator cannot record")
        }.also { it.open() }

        // When
        Maestro(driver).use {
            assertThrows<IllegalStateException> {
                runBlocking {
                    Orchestra(it, artifactsDir = artifactsDir, lookupTimeoutMs = 0L, optionalLookupTimeoutMs = 0L)
                        .runFlow(commands)
                }
            }
        }

        // Then: the command fails, and no empty clip is left on disk for the manifest to report.
        assertThat(artifactsDir.resolve("startRecording/156_clip.mp4").toFile().exists()).isFalse()
    }

    @Test
    fun `Case 157 - Crash report is collected for the launched app when its appId is templated in a nested flow`(@TempDir artifactsDir: Path) {
        // Given: three subflows deep, a conditional runFlow launches `${APP_ID || 'com.example.app'}`
        // with APP_ID unset; then tapping "Log in" crashes the app.
        val commands = readCommands("157_crash_report_app_id_nested_launch")

        var crashReportRequestedFor: String? = "<crash collection was not called>"
        val driver = object : FakeDriver() {
            override fun tap(point: Point) = throw MaestroException.AppCrash("App crashed")

            override fun collectCrashArtifacts(appId: String?, sinceEpochMs: Long, outputDir: File): List<CapturedDeviceArtifact> {
                crashReportRequestedFor = appId
                return emptyList()
            }
        }
        driver.setLayout(FakeLayoutElement().apply { element { text = "Log in"; bounds = Bounds(0, 0, 100, 100) } })
        driver.addInstalledApp("com.example.app")
        driver.open()

        // When
        Maestro(driver).use {
            assertThrows<MaestroException.AppCrash> {
                runBlocking {
                    Orchestra(it, artifactsDir = artifactsDir, lookupTimeoutMs = 0L, optionalLookupTimeoutMs = 0L)
                        .runFlow(commands)
                }
            }
        }

        // Then: the driver is asked for the crash report of the app that was launched.
        driver.assertHasEvent(Event.LaunchApp(appId = "com.example.app"))
        assertThat(crashReportRequestedFor).isEqualTo("com.example.app")
    }

    @Test
    fun `Case 158 - A failed flow whose app left a crash report escapes as AppCrash`(@TempDir artifactsDir: Path) {
        // Given: the flow fails on an ordinary assertion, and the app left a crash report.
        val commands = readCommands("158_crash_report_failed_flow")
        val driver = crashReportingDriver()

        // When
        val crash = Maestro(driver).use {
            assertThrows<MaestroException.AppCrash> {
                runBlocking {
                    Orchestra(it, artifactsDir = artifactsDir, lookupTimeoutMs = 0L, optionalLookupTimeoutMs = 0L)
                        .runFlow(commands)
                }
            }
        }

        // Then: the crash carries the report's reason; the step's own failure is kept alongside it.
        assertThat(crash.message).isEqualTo("EXC_BREAKPOINT (SIGTRAP)")
        assertThat(crash.suppressed.single()).isInstanceOf(MaestroException.AssertionFailure::class.java)
        assertThat(artifactsDir.resolve("logs/crash-report.txt").toFile().readText()).isEqualTo("crash")
    }

    @Test
    fun `Case 158 - The crash escapes without an artifacts folder too`() {
        // Detecting the crash is the device's job and raising it is Orchestra's; neither depends on
        // artifacts being written.
        val commands = readCommands("158_crash_report_failed_flow")
        val driver = crashReportingDriver()

        Maestro(driver).use {
            assertThrows<MaestroException.AppCrash> {
                runBlocking { orchestra(it).runFlow(commands) }
            }
        }
    }

    @Test
    fun `Case 158 - The crash escapes even when the consumer resolves command failures with FAIL`(@TempDir artifactsDir: Path) {
        val commands = readCommands("158_crash_report_failed_flow")
        val driver = crashReportingDriver()

        Maestro(driver).use {
            assertThrows<MaestroException.AppCrash> {
                runBlocking {
                    Orchestra(
                        it,
                        artifactsDir = artifactsDir,
                        lookupTimeoutMs = 0L,
                        optionalLookupTimeoutMs = 0L,
                        onCommandFailed = { _, _, _ -> Orchestra.ErrorResolution.FAIL },
                    ).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 159 - A passing flow with a crash report still passes and keeps the report`(@TempDir artifactsDir: Path) {
        val commands = readCommands("159_crash_report_passing_flow")
        val driver = crashReportingDriver()

        val result = Maestro(driver).use {
            runBlocking {
                Orchestra(it, artifactsDir = artifactsDir, lookupTimeoutMs = 0L, optionalLookupTimeoutMs = 0L)
                    .runFlow(commands)
            }
        }

        assertThat(result.success).isTrue()
        assertThat(result.artifactManifest.entries.map { it.kind }).contains(ArtifactKind.CRASH_REPORT)
    }

    @Test
    fun `Case 160 - Tapping an element and opening a link pass the flow's evaluated appId to the driver`() {
        // Given: the flow declares `appId: ${APP_ID}` and APP_ID comes from the environment.
        val commands = readCommands("160_templated_app_id_tap_and_open_link") { mapOf("APP_ID" to "com.example.app") }

        val settleAppIds = mutableListOf<String?>()
        var openLinkAppId: String? = "<openLink was not called>"
        val driver = object : FakeDriver() {
            override fun waitForAppToSettle(initialHierarchy: maestro.ViewHierarchy?, appId: String?, timeoutMs: Int?): maestro.ViewHierarchy? {
                settleAppIds += appId
                return super.waitForAppToSettle(initialHierarchy, appId, timeoutMs)
            }

            override fun openLink(link: String, appId: String?, autoVerify: Boolean, browser: Boolean) {
                openLinkAppId = appId
                super.openLink(link, appId, autoVerify, browser)
            }
        }
        driver.setLayout(FakeLayoutElement().apply { element { text = "Log in"; bounds = Bounds(0, 0, 100, 100) } })
        driver.open()

        // When
        val result = Maestro(driver).use {
            runBlocking {
                Orchestra(it, lookupTimeoutMs = 0L, optionalLookupTimeoutMs = 0L).runFlow(commands)
            }
        }

        // Then: the driver sees the resolved package, not the literal `${APP_ID}`.
        assertThat(result.success).isTrue()
        driver.assertHasEvent(Event.Tap(Point(50, 50)))
        assertThat(settleAppIds).contains("com.example.app")
        assertThat(settleAppIds).doesNotContain("\${APP_ID}")
        assertThat(openLinkAppId).isEqualTo("com.example.app")
    }

    /** A device on which the app under test left a crash report during the flow. */
    private fun crashReportingDriver(): FakeDriver = object : FakeDriver() {
        override fun findAppCrash(appId: String, sinceEpochMs: Long) =
            AppCrashReport(message = "EXC_BREAKPOINT (SIGTRAP)", content = "crash")
    }.also {
        it.setLayout(FakeLayoutElement())
        it.addInstalledApp("com.example.app")
        it.open()
    }

    @Test
    fun `Case 099 - Screen recording`() {
        // Given
        val commands = readCommands("099_screen_recording")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.StartRecording,
                Event.StopRecording,
            )
        )
        assert(File("099_screen_recording.mp4").exists())
    }

    @Test
    fun `Case 100 - tapOn multiple times`() {
        // Given
        val commands = readCommands("100_tapOn_multiple_times")

        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }


        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), 3)
    }

    @Test
    fun `Case 101 - doubleTapOn`() {
        // Given
        val commands = readCommands("101_doubleTapOn")

        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }


        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), 2)
    }

    @Test
    fun `Case 102 - GraalJs config`() {
        // given
        val commands = readCommands("102_graaljs")
        val driver = driver { }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEvents(
            listOf(
                Event.InputText("foo"),
                Event.InputText("bar"),
            )
        )
    }

    @Test
    fun `Case 103 - execute onFlowStart and onFlowComplete hooks`() {
        // given
        val commands = readCommands("103_on_flow_start_complete_hooks")
        val driver = driver { }
        val receivedLogs = mutableListOf<String>()

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(
                    it,
                    onCommandMetadataUpdate = { _, metadata ->
                        receivedLogs += metadata.logMessages
                    }
                ).runFlow(commands)
            }
        }

        // Then
        assertThat(receivedLogs).containsExactly(
            "setup",
            "teardown",
        ).inOrder()
        driver.assertEvents(
            listOf(
                Event.InputText("test1"),
                Event.Tap(Point(100, 200)),
                Event.InputText("test2"),
            )
        )
    }

    @Test
    fun `Case 104 - execute onFlowStart and onFlowComplete hooks when flow failed`() {
        // Given
        val commands = readCommands("104_on_flow_start_complete_hooks_flow_failed")

        val driver = driver {
            element {
                id = "another_id"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When & Then
        assertThrows<MaestroException.AssertionFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
        driver.assertEvents(
            listOf(
                Event.InputText("test1"),
                Event.InputText("test2"),
            )
        )
    }

    @Test
    fun `Case 105 - execute onFlowStart and onFlowComplete when js output is set`() {
        // Given
        val commands = readCommands("105_on_flow_start_complete_when_js_output_set")

        val driver = driver {
        }
        val receivedLogs = mutableListOf<String>()

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(
                    it,
                    onCommandMetadataUpdate = { _, metadata ->
                        receivedLogs += metadata.logMessages
                    }
                ).runFlow(commands)
            }
        }

        // Then
        assertThat(receivedLogs).containsExactly(
            "setup",
            "teardown",
        ).inOrder()
    }

    @Test
    fun `Case 106 - execute onFlowStart and onFlowComplete when js output is set with subflows`() {
        // Given
        val commands = readCommands("106_on_flow_start_complete_when_js_output_set_subflows")

        val driver = driver {
        }
        val receivedLogs = mutableListOf<String>()

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(
                    it,
                    onCommandMetadataUpdate = { _, metadata ->
                        receivedLogs += metadata.logMessages
                    }
                ).runFlow(commands)
            }
        }

        // Then
        assertThat(receivedLogs).containsExactly(
            "subflow",
            "setup subflow",
            "teardown subflow",
        ).inOrder()
    }

    @Test
    fun `Case 107 - execute defineVariablesCommand before onFlowStart and onFlowComplete are executed`() {
        // Given
        val commands = readCommands("107_define_variables_command_before_hooks")

        val driver = driver {
        }
        driver.addInstalledApp("com.example.app")
        val receivedLogs = mutableListOf<String>()

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(
                    it,
                    onCommandMetadataUpdate = { _, metadata ->
                        receivedLogs += metadata.logMessages
                    }
                ).runFlow(commands)
            }
        }

        // Then
        assertThat(receivedLogs).containsExactly(
            "com.example.app",
        ).inOrder()
        driver.assertEvents(
            listOf(
                Event.LaunchApp("com.example.app")
            )
        )
    }

    @Test
    fun `Case 108 - fail the flow and skip commands in case of onStart hook failure`() {
        // Given
        val commands = readCommands("108_failed_start_hook")
        val driver = driver {
        }
        val receivedLogs = mutableListOf<String>()

        // When & Then
        assertThrows<MaestroException.AssertionFailure> {
            val result = Maestro(driver).use {
                runBlocking {
                    orchestra(
                        it,
                        onCommandMetadataUpdate = { _, metadata ->
                            receivedLogs += metadata.logMessages
                        }
                    ).runFlow(commands)
                }
            }

            assertThat(result.success).isFalse()
        }
        assertThat(receivedLogs).containsExactly(
            "on start",
            "on complete",
        ).inOrder()
    }

    @Test
    fun `Case 109 - fail the flow and execute commands in case of onComplete hook failure`() {
        // Given
        val commands = readCommands("109_failed_complete_hook")
        val driver = driver {
        }
        val receivedLogs = mutableListOf<String>()

        // When & Then
        assertThrows<MaestroException.AssertionFailure> {
            val result = Maestro(driver).use {
                runBlocking {
                    orchestra(
                        it,
                        onCommandMetadataUpdate = { _, metadata ->
                            receivedLogs += metadata.logMessages
                        }
                    ).runFlow(commands)
                }
            }

            assertThat(result.success).isFalse()
        }
        assertThat(receivedLogs).containsExactly(
            "on start",
            "main flow",
            "on complete",
        ).inOrder()
    }

    @Test
    fun `Case 110 - addMedia command emits add media event with correct path`() {
        // given
        val commands = readCommands("110_add_media_device")
        val driver = driver {}

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEvents(listOf(Event.AddMedia))
    }

    @Test
    fun `Case 111 - addMedia command allows adding multiple media`() {
        // given
        val commands = readCommands("111_add_multiple_media")
        val driver = driver { }

        // when
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // then
        driver.assertEvents(listOf(Event.AddMedia, Event.AddMedia, Event.AddMedia))
    }

    @Test
    fun `Case 112 - Scroll until view is visible - with element center`() {
        // Given
        val commands = readCommands("112_scroll_until_visible_center")
        val info = driver { }.deviceInfo()

        val elementBounds = Bounds(0, 0 + info.heightGrid, 100, 100 + info.heightGrid)
        val driver = driver {
            element {
                text = "Test"
                bounds = elementBounds
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                assertThat(orchestra(it).runFlow(commands).success).isTrue()
            }
        }

        // Then
        driver.assertEvents(
            listOf(
                Event.SwipeElementWithDirection(Point(270, 480), SwipeDirection.UP, 1),
            )
        )
    }

    @Test
    fun `Case 113 - Tap on element - with app settle timeout`() {
        // Given
        val commands = readCommands("113_tap_on_element_settle_timeout")

        val driver = driver {
            element {
                mutatingText = {
                    "The time is ${System.nanoTime()}"
                }
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        var elapsedTime: Long
        Maestro(driver).use { maestro ->
            elapsedTime = measureTimeMillis {
                runBlocking {
                    orchestra(maestro).runFlow(commands)
                }
            }
        }

        // Then
        // No test failure
        assertThat(elapsedTime).isAtMost(1000L)
        driver.assertEventCount(Event.Tap(Point(50, 50)), expectedCount = 1)
    }

    @Test
    fun `Case 114 - child of selector`() {
        // Given
        val commands = readCommands("114_child_of_selector")

        val driver = driver {
            element {
                id = "id1"
                bounds = Bounds(0, 0, 200, 600)

                element {
                    bounds = Bounds(0, 0, 200, 200)
                    text = "parent_id_1"
                    element {
                        text = "child_id"
                        bounds = Bounds(0, 0, 100, 200)
                    }
                }
                element {
                    bounds = Bounds(0, 200, 200, 400)
                    text = "parent_id_2"
                    element {
                        text = "child_id"
                        bounds = Bounds(0, 200, 100, 400)
                    }
                }
                element {
                    bounds = Bounds(0, 400, 200, 600)
                    text = "parent_id_3"
                    element {
                        text = "child_id_1"
                        bounds = Bounds(0, 400, 100, 600)
                    }
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failures
        driver.assertNoInteraction()

    }

    @Test
    fun `Case 115 - airplane mode`() {
        val commands = readCommands("115_airplane_mode")
        val driver = driver { }

        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }
    }

    @Test
    fun `Case 116 - Kill app`() {
        // Given
        val commands = readCommands("116_kill_app")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.KillApp("com.example.app"))
        driver.assertHasEvent(Event.KillApp("another.app"))
    }

    @Test
    fun `Case 117 - Scroll until view is visible - with speed and timeout evaluate`() {
        // Given
        val commands = readCommands("117_scroll_until_visible_speed")
        val expectedDuration = "601"
        val expectedTimeout = "20000"
        val info = driver { }.deviceInfo()

        val elementBounds = Bounds(0, 0 + info.heightGrid, 100, 100 + info.heightGrid)
        val driver = driver {
            element {
                id = "maestro"
                bounds = elementBounds
            }
        }

        // When
        var scrollDuration = "0"
        var timeout = "0"
        Maestro(driver).use {
            runBlocking {
                orchestra(it, onCommandMetadataUpdate = { _, metaData ->
                    scrollDuration = metaData.evaluatedCommand?.scrollUntilVisible?.scrollDuration.toString()
                    timeout = metaData.evaluatedCommand?.scrollUntilVisible?.timeout.toString()
                }).runFlow(commands)
            }
        }

        // Then
        assertThat(scrollDuration).isEqualTo(expectedDuration)
        assertThat(timeout).isEqualTo(expectedTimeout)
        driver.assertEvents(
            listOf(
                Event.SwipeElementWithDirection(Point(270, 480), SwipeDirection.UP, expectedDuration.toLong()),
            )
        )
    }

    @Test
    fun `Case 118 - Scroll until view is visible - speed outside 0 to 100 is rejected`() {
        // Given
        val commands = readCommands("118_scroll_until_visible_negative")
        val info = driver { }.deviceInfo()

        val elementBounds = Bounds(0, 0 + info.heightGrid, 100, 100 + info.heightGrid)
        val driver = driver {
            element {
                id = "maestro"
                bounds = elementBounds
            }
        }

        // When / Then: an out-of-range speed fails as a test error instead of silently defaulting.
        Maestro(driver).use {
            assertThrows<MaestroException.InvalidCommand> {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `Case 119 - Retry set of commands with n attempts`() {
        // Given
        val commands = readCommands("119_retry_commands")

        var counter = 0
        val driver = driver {
            val indicator = element {
                text = counter.toString()
                bounds = Bounds(0, 100, 100, 200)
            }

            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                    counter++
                    if (counter == 1) {
                        // A MaestroException subtype — the kind retry is actually meant to handle
                        // (test-level flake). Retry only replays on MaestroException now; see
                        // `retryCommand only retries on MaestroException` below.
                        throw MaestroException.UnableToLaunchApp("Flake on first attempt")
                    }
                    indicator.text = counter.toString()
                }
            }

        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.Scroll,
                Event.TakeScreenshot,
                /**----after retry----**/
                Event.Scroll,
                Event.TakeScreenshot,
                Event.Tap(Point(50, 50)),
                Event.Scroll,
            )
        )
    }

    @Test
    fun `Case 120 - Tap on element - Retry if no UI change opt-in`() {
        // Given
        val commands = readCommands("120_tap_on_element_retryTapIfNoChange")

        val driver = driver {
            element {
                text = "Primary button"
                bounds = Bounds(0, 0, 100, 100)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEventCount(Event.Tap(Point(50, 50)), expectedCount = 2)
    }

    @Test
    fun `Case 121 - Cancellation before the flow starts skips all the commands`() {
        val commands = readCommands("098_runscript_conditionals")
        val info = driver { }.deviceInfo()

        val elementBounds = Bounds(0, 0 + info.heightGrid, 100, 100 + info.heightGrid)
        val driver = driver {
            element {
                id = "maestro"
                bounds = elementBounds
            }
        }

        var skipped = 0
        var completed = 0

        // When
        Maestro(driver).use { maestro ->
            runBlocking {
                val job = Job()
                val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

                val flowJob = scope.launch(job) {
                    // Cancel the job immediately — before runFlow starts
                    coroutineContext.cancel()

                    Orchestra(
                        maestro,
                        lookupTimeoutMs = 0L,
                        optionalLookupTimeoutMs = 0L,
                        onCommandComplete = { _, _ -> completed += 1 },
                        onCommandSkipped = { _, _ -> skipped += 1 },
                    ).runFlow(commands)
                }

                try {
                    flowJob.join()
                } catch (e: CancellationException) {
                    // Expected
                }

                scope.cancel()
            }
        }

        // Then — cancellation now throws immediately, no commands are skipped or completed
        assertThat(skipped).isEqualTo(0)
        assertThat(completed).isEqualTo(0)
    }

    @Test
    fun `Case 122 - Pause and resume works`() {
        // Given
        val commands = readCommands("122_pause_resume")
        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                clickable = true
                onClick = { element ->
                    element.text = "Clicked"
                }
            }
        }
        driver.addInstalledApp("com.example.app")
        val executedCommands = mutableListOf<String>()
        val maestro = Maestro(driver)
        val flowController = FlowControllerTest()
        val orchestra = Orchestra(
            maestro = maestro,
            flowController = flowController
        )

        // When
        runBlocking {
            val flowJob = launch {
                orchestra(
                    maestro,
                    onCommandMetadataUpdate = { cmd, metadata ->
                        val commandName = when {
                            cmd.launchAppCommand != null -> "LaunchAppCommand"
                            cmd.inputTextCommand != null -> "InputTextCommand"
                            cmd.tapOnElement != null -> "TapOnCommand"
                            cmd.defineVariablesCommand != null -> "DefineVariablesCommand"
                            cmd.applyConfigurationCommand != null -> "ApplyConfigurationCommand"
                            else -> "UnknownCommand"
                        }
                        executedCommands.add(commandName)
                    }
                ).runFlow(commands)
            }

            delay(100)
            orchestra.pause()
            assertThat(orchestra.isPaused).isTrue()

            val commandsBeforeResume = executedCommands.toList()
            delay(100)
            assertThat(executedCommands).isEqualTo(commandsBeforeResume)

            orchestra.resume()
            assertThat(orchestra.isPaused).isFalse()

            flowJob.join()
        }

        // Then
        assertThat(executedCommands).containsAtLeast(
            "LaunchAppCommand",
            "InputTextCommand",
            "TapOnCommand"
        ).inOrder()

        driver.assertEvents(
            listOf(
                Event.LaunchApp("com.example.app"),
                Event.InputText("Test after pause resume"),
                Event.Tap(Point(50, 50))
            )
        )
    }

    @Test
    fun `Case 123 - Pause and resume preserves JsEngine`() {
        // Given
        val commands = readCommands("123_pause_resume_preserves_js_engine")
        val driver = driver { }
        driver.addInstalledApp("com.example.app")
        val executedCommands = mutableListOf<String>()
        val maestro = Maestro(driver)
        val flowController = FlowControllerTest()
        val orchestra = Orchestra(
            maestro = maestro,
            flowController = flowController
        )

        // When
        runBlocking {
            val flowJob = launch {
                orchestra(
                    maestro,
                    onCommandMetadataUpdate = { cmd, metadata ->
                        val commandName = when {
                            cmd.launchAppCommand != null -> "LaunchAppCommand"
                            cmd.inputTextCommand != null -> "InputTextCommand"
                            cmd.evalScriptCommand != null -> "EvalScriptCommand"
                            cmd.defineVariablesCommand != null -> "DefineVariablesCommand"
                            cmd.applyConfigurationCommand != null -> "ApplyConfigurationCommand"
                            else -> "UnknownCommand"
                        }
                        executedCommands.add(commandName)
                    }
                ).runFlow(commands)
            }

            // Let both inputText commands run before pause
            delay(100)

            // Pause after both inputText commands
            orchestra.pause()
            assertThat(orchestra.isPaused).isTrue()

            // Verify no new commands execute during pause
            val commandsBeforeResume = executedCommands.toList()
            delay(100)
            assertThat(executedCommands).isEqualTo(commandsBeforeResume)

            // Resume the flow
            orchestra.resume()
            assertThat(orchestra.isPaused).isFalse()

            // Wait for the flow to complete
            flowJob.join()
        }

        // Then
        // Verify commands were executed in the expected order
        assertThat(executedCommands).containsAtLeast(
            "DefineVariablesCommand",
            "ApplyConfigurationCommand",
            "LaunchAppCommand",
            "EvalScriptCommand",  // First evalScript that sets up variables
            "InputTextCommand",    // First input using preMessage
            "InputTextCommand",    // Second input using message
            "EvalScriptCommand"    // Second evalScript that verifies state
        ).inOrder()

        // Verify the flow completed successfully with both messages
        driver.assertEvents(
            listOf(
                Event.LaunchApp("com.example.app"),
                Event.InputText("Hello from pre-message"),     // First message
                Event.InputText("Hello from preserved JS state!")  // Second message
            )
        )
    }

    @Test
    fun `Case 124 - Cancellation during flow execution`() {
        // Given
        val commands = readCommands("124_cancellation_during_flow_execution")
        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                clickable = true
                onClick = { element ->
                    element.text = "Button was clicked"
                }
            }
        }
        driver.addInstalledApp("com.example.app")

        var completed = 0
        var skipped = 0
        val executedCommands = mutableListOf<String>()
        val cancellationSignal = CompletableDeferred<Unit>()
        val activeFlows = mutableMapOf<String, Job?>()

        // When
        Maestro(driver).use { maestro ->
            runBlocking {
                val supervisorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val flowId = "test-flow-124"

                val flowJob = supervisorScope.launch {
                    try {
                        val orchestra = Orchestra(
                            maestro,
                            onCommandComplete = { _, cmd ->
                                completed += 1
                                // Signal cancellation after InputText completes,
                                // so we know the driver event has been recorded.
                                if (cmd.inputTextCommand != null && !cancellationSignal.isCompleted) {
                                    cancellationSignal.complete(Unit)
                                }
                            },
                            onCommandSkipped = { _, _ -> skipped += 1 },
                            onCommandMetadataUpdate = { cmd, _ ->
                                val commandName = when {
                                    cmd.launchAppCommand != null -> "LaunchAppCommand"
                                    cmd.inputTextCommand != null -> "InputTextCommand"
                                    cmd.evalScriptCommand != null -> "EvalScriptCommand"
                                    cmd.defineVariablesCommand != null -> "DefineVariablesCommand"
                                    cmd.applyConfigurationCommand != null -> "ApplyConfigurationCommand"
                                    cmd.tapOnElement != null -> "TapOnCommand"
                                    else -> "UnknownCommand"
                                }
                                executedCommands.add(commandName)
                            }
                        )

                        activeFlows[flowId] = coroutineContext[Job]

                        try {
                            orchestra.runFlow(commands)
                        } finally {
                            activeFlows.remove(flowId)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        throw e
                    }
                }

                cancellationSignal.await()
                activeFlows[flowId]?.cancel()

                try {
                    flowJob.join()
                } catch (e: CancellationException) {
                    // Expected
                }
            }
        }

        // Then
        assertThat(completed).isGreaterThan(0)
        // Cancellation now throws immediately — no commands are "skipped"
        assertThat(skipped).isEqualTo(0)

        assertThat(executedCommands).containsAtLeast(
            "LaunchAppCommand",
            "EvalScriptCommand",
            "InputTextCommand"
        ).inOrder()

        // Intentionally NOT asserting `executedCommands.doesNotContain("TapOnCommand")`:
        // `executedCommands` is populated from `onCommandMetadataUpdate`, which fires
        // when Orchestra begins evaluating a command — before the next cancellation
        // checkpoint. External cancellation is `Job.cancel()` on the outer thread; it
        // only sets a flag, and cancellation lands at the next suspension point. On a
        // slow CI the metadata update for `tap` can fire before the flag is observed,
        // causing a flake. The deterministic check that tap never actually EXECUTED
        // is `driver.assertEvents(...)` below — the driver only records events that
        // reached execution, so a racing metadata update doesn't pollute it.
        driver.assertEvents(
            listOf(
                Event.LaunchApp("com.example.app"),
                Event.InputText("Hello before cancellation")
            )
        )

        assertThat(activeFlows).isEmpty()
    }

    @Test
    fun `Case 125 - Assert visible by CSS selector`() {
        // Given
        val commands = readCommands("125_assert_by_css")

        val driver = driver {
            element {
                bounds = Bounds(0, 0, 100, 100)
                text = "Test Element"
                matchesCssFilter = ".test"
            }
        }

        driver.addInstalledApp("http://example.com")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
    }

    @Test
    fun `Case 144 - Tap by CSS selector on element with children`() {
        // Regression test for https://github.com/mobile-dev-inc/Maestro/issues/3263
        // The on-device CSS query returns the matched element without its descendants, while the
        // full hierarchy carries them. Matching whole TreeNodes (whose equality includes children)
        // dropped any element that wraps others, so a quoted selector targeting a button with a
        // nested <span> reported "Element not found". The selector also contains single quotes,
        // which previously broke out of the JS string literal used to inject it.
        val commands = readCommands("144_tap_by_css_on_element_with_children")

        val driver = driver {
            element {
                text = "Open user menu"
                bounds = Bounds(0, 0, 100, 100)
                matchesCssFilter = "button[aria-label='Open user menu']"

                element {
                    text = "FR"
                    bounds = Bounds(10, 10, 90, 90)
                }
            }
        }

        driver.addInstalledApp("http://example.com")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then — the button (not its child) was tapped at its center
        driver.assertEventCount(Event.Tap(Point(50, 50)), expectedCount = 1)
    }

    @Test
    fun `Case 161 - CSS lookup asks the browser no more often on a deeply nested page`() {
        // Each CSS query is a browser round trip, so their number must not grow with the page.
        // It used to be one per node per nesting level.
        val commands = readCommands("161_css_lookup_in_nested_page")

        fun FakeLayoutElement.menuAndCell() {
            element {
                text = "Open menu"
                bounds = Bounds(0, 0, 100, 100)
                matchesCssFilter = ".menu"
            }
            element {
                text = "Row"
                bounds = Bounds(0, 100, 100, 200)

                element {
                    text = "Cell"
                    bounds = Bounds(0, 100, 50, 200)
                    matchesCssFilter = ".cell"
                }
            }
        }

        fun FakeLayoutElement.nest(depth: Int, index: Int) {
            element {
                text = "Level $depth of branch $index"
                bounds = Bounds(0, 200 + index, 100, 201 + index)
                if (depth > 1) nest(depth - 1, index)
            }
        }

        val smallPage = driver { menuAndCell() }
        val nestedPage = driver {
            menuAndCell()
            repeat(20) { index -> nest(depth = 10, index = index) }
        }

        // When
        listOf(smallPage, nestedPage).forEach { driver ->
            driver.addInstalledApp("http://example.com")
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }

        // Then
        listOf(smallPage, nestedPage).forEach { driver ->
            driver.assertEventCount(Event.Tap(Point(50, 50)), expectedCount = 1)
            driver.assertEventCount(Event.Tap(Point(50, 150)), expectedCount = 1)
        }
        // One query per CSS selector per lookup: two commands, one CSS selector each.
        assertThat(smallPage.onDeviceQueryCount).isEqualTo(2)
        assertThat(nestedPage.onDeviceQueryCount).isEqualTo(2)
    }

    @Test
    fun `Case 126 - Set orientation`() {
        // Given
        val commands = readCommands("126_set_orientation")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(Event.SetOrientation(DeviceOrientation.PORTRAIT))
        driver.assertHasEvent(Event.SetOrientation(DeviceOrientation.LANDSCAPE_LEFT))
        driver.assertHasEvent(Event.SetOrientation(DeviceOrientation.LANDSCAPE_RIGHT))
        driver.assertHasEvent(Event.SetOrientation(DeviceOrientation.UPSIDE_DOWN))
    }

    @Test
    fun `Case 126 - Set orientation with env variables`() {
        // Given
        val commands = readCommands("126_set_orientation_with_env")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        driver.assertHasEvent(Event.SetOrientation(DeviceOrientation.PORTRAIT))
        driver.assertHasEvent(Event.SetOrientation(DeviceOrientation.LANDSCAPE_LEFT))
        driver.assertHasEvent(Event.SetOrientation(DeviceOrientation.LANDSCAPE_RIGHT))
        driver.assertHasEvent(Event.SetOrientation(DeviceOrientation.UPSIDE_DOWN))
    }

    @Test
    fun `Case 127 GraalJS - Environment variables should be isolated between flows`() {
        // Test that environment variables are isolated between flows using GraalJS engine
        val commands = readCommands("127_env_vars_isolation_graaljs")
        val driver = driver {}

        Maestro(driver).use {
            runBlocking {
                // Should succeed - uses positive assertions to verify isolation works
                orchestra(it).runFlow(commands)
            }
        }
    }

    @Test
    fun `Case 128 - Random Data Generation`() {
        // Test that environment variables are isolated between flows using GraalJS engine
        val commands = readCommands("128_datafaker_graaljs")
        val driver = driver {}

        Maestro(driver).use {
            runBlocking {
                // Should succeed - uses positive assertions to verify engine runs and validates data
                orchestra(it).runFlow(commands)
            }
        }
    }

    @Test
    fun `Case 129 - Text and ID with child elements`() {
        // Given
        // We're looking for an element with the given text and id, but it has a child element that is only a partial match
        val commands = readCommands("129_text_and_id")
        val driver = driver {
            element {
                id = "some_id"
                text = "some_text"
                bounds = Bounds(0, 0, 200, 200)

                element {
                    id = ""
                    text = "some_text"
                    bounds = Bounds(50, 50, 150, 150)
                }
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure - if we reach this point, the test passed successfully
    }

    @Test
    fun `Case 130 - Duplicate elements case for checking deepestHierarchy is working`() {
        // Given
        // We're looking for an element with the given text and id, but it has a child element that is only a partial match
        val commands = readCommands("130_text_and_index")
        val driver = driver {
            id = "0"
            element {
                id = "1"
                text = "some_text"
                bounds = Bounds(0, 0, 200, 200)
            }
            element {
                id = "2"
                text = "some_text"
                bounds = Bounds(0, 0, 200, 200)
                element {
                    id = "3"
                    text = "some_text"
                    bounds = Bounds(0, 0, 200, 200)

                    element {
                        id = "4"
                        text = "some_text"
                        bounds = Bounds(50, 50, 150, 150)
                    }
                }
            }

        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure - if we reach this point, the test passed successfully
    }

    @Test
    fun `Case 131 - Set Permissions on an installed app`() {
        // Given
        val commands = readCommands("131_setPermissions")

        val driver = driver {
        }
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertHasEvent(Event.SetPermissions(appId = "com.example.app", permissions = mapOf("all" to "deny", "notifications" to "unset")))
    }


    @Test
    fun `Case 132 - repeatWhile respects coroutine timeout and gets cancelled`() {
        // Given
        // You can reuse 075_repeat_while.yaml or make a dedicated one that just keeps the while true.
        val commands = readCommands("075_repeat_while")

        val driver = driver {
            element {
                text = "Value 0"
                bounds = Bounds(0, 100, 100, 100)
            }

            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                }
            }
        }

        var completed = 0
        var skipped = 0
        val executedCommands = mutableListOf<String>()

        Maestro(driver).use { maestro ->
            // When & Then
            runBlocking {
                // Optional: mirror Case 124 style and isolate flow in its own scope
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

                try {
                    withTimeout(2000) {
                        val orchestra = Orchestra(
                            maestro = maestro,
                            lookupTimeoutMs = 0L,
                            optionalLookupTimeoutMs = 0L,
                            onCommandComplete = { _, _ -> completed += 1 },
                            onCommandSkipped = { _, _ -> skipped += 1 },
                        )

                        orchestra.runFlow(commands)
                    }
                    fail("Expected TimeoutCancellationException")
                } catch (e: TimeoutCancellationException) {
                    // Expected — cancellation properly propagated
                } finally {
                    scope.coroutineContext[Job]?.cancel()
                }
            }
        }

        // Some commands completed before timeout
        assertThat(completed).isGreaterThan(0)

        // Cancellation now throws immediately — no commands are "skipped"
        assertThat(skipped).isEqualTo(0)
    }

    @Test
    fun `Case 140 - scrollUntilVisible respects coroutine cancellation`() {
        // No matching element exists, so scrollUntilVisible loops until its 60s timeout.
        // We cancel via withTimeout(2000) — Orchestra should stop within ~2s, not 60s.
        val driver = driver {
            // No elements — selector will never match, so scrollUntilVisible loops forever
        }

        var startedCommands = 0

        Maestro(driver).use { maestro ->
            val exception = assertThrows<TimeoutCancellationException> {
                runBlocking {
                    withTimeout(2000) {
                        val orchestra = Orchestra(
                            maestro = maestro,
                            lookupTimeoutMs = 0L,
                            optionalLookupTimeoutMs = 0L,
                            onCommandStart = { _, _ -> startedCommands++ },
                        )

                        orchestra.runFlow(
                            listOf(
                                MaestroCommand(
                                    scrollUntilVisible = ScrollUntilVisibleCommand(
                                        selector = ElementSelector(textRegex = "Hidden"),
                                        direction = ScrollDirection.DOWN,
                                        timeout = "60000",
                                        visibilityPercentage = 100,
                                        centerElement = false,
                                    )
                                ),
                                // This command should never start
                                MaestroCommand(
                                    tapOnElement = TapOnElementCommand(
                                        selector = ElementSelector(textRegex = "Hidden"),
                                    )
                                ),
                            )
                        )
                    }
                }
            }

            // scrollUntilVisible started
            assertThat(startedCommands).isEqualTo(1)
            // Swipes happened (loop was running before cancellation)
            driver.assertAnyEvent { it is Event.SwipeElementWithDirection }
        }
    }

    @Test
    fun `Case 141 - retryCommand respects coroutine cancellation`() {
        // Retry wraps a command that always fails. maxRetries is high.
        // withTimeout should cancel before all retries are exhausted.
        val driver = driver {
            // No elements — tap will always fail
        }

        var startedCommands = 0

        Maestro(driver).use { maestro ->
            assertThrows<TimeoutCancellationException> {
                runBlocking {
                    withTimeout(2000) {
                        val orchestra = Orchestra(
                            maestro = maestro,
                            lookupTimeoutMs = 0L,
                            optionalLookupTimeoutMs = 0L,
                            onCommandStart = { _, _ -> startedCommands++ },
                        )

                        orchestra.runFlow(
                            listOf(
                                MaestroCommand(
                                    retryCommand = RetryCommand(
                                        maxRetries = "3",
                                        commands = listOf(
                                            MaestroCommand(
                                                scrollUntilVisible = ScrollUntilVisibleCommand(
                                                    selector = ElementSelector(textRegex = "NonExistent"),
                                                    direction = ScrollDirection.DOWN,
                                                    timeout = "60000",
                                                    visibilityPercentage = 100,
                                                    centerElement = false,
                                                )
                                            )
                                        ),
                                        config = null,
                                    )
                                ),
                            )
                        )
                    }
                }
            }

            // Retry started (at least one onCommandStart for the retry command)
            assertThat(startedCommands).isGreaterThan(0)
        }
    }

    @Test
    fun `retryCommand only retries on MaestroException, propagates other throwables without retrying`() {
        // Retry is intended for flaky test-level failures (element not found, assertion
        // failures, etc.) — all of which surface as MaestroException. Infrastructure
        // failures (driver stopped responding, network errors, JS evaluation bugs)
        // should NOT be replayed against the same broken state; they should surface
        // immediately so the worker can classify and retry the whole job.

        var tapCount = 0
        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                    tapCount++
                    throw RuntimeException("infra failure — not a MaestroException")
                }
            }
        }

        val thrown = assertThrows<RuntimeException> {
            Maestro(driver).use { maestro ->
                runBlocking {
                    orchestra(maestro).runFlow(
                        listOf(
                            MaestroCommand(
                                retryCommand = RetryCommand(
                                    maxRetries = "3",
                                    commands = listOf(
                                        MaestroCommand(
                                            tapOnElement = TapOnElementCommand(
                                                selector = ElementSelector(textRegex = "Button"),
                                            ),
                                        ),
                                    ),
                                    config = null,
                                ),
                            ),
                        )
                    )
                }
            }
        }

        // The original non-MaestroException propagated without being wrapped or swallowed
        assertThat(thrown.message).isEqualTo("infra failure — not a MaestroException")
        assertThat(thrown).isNotInstanceOf(MaestroException::class.java)

        // The inner tap ran exactly once — no retries were attempted
        assertThat(tapCount).isEqualTo(1)
    }

    @Test
    fun `retryCommand retries on MaestroException until success`() {
        // Positive path: retry does its job on test-level flake (MaestroException subtype).

        var tapCount = 0
        val driver = driver {
            element {
                text = "Button"
                bounds = Bounds(0, 0, 100, 100)
                onClick = {
                    tapCount++
                    if (tapCount == 1) {
                        throw MaestroException.UnableToLaunchApp("flake on first attempt")
                    }
                }
            }
        }

        Maestro(driver).use { maestro ->
            runBlocking {
                orchestra(maestro).runFlow(
                    listOf(
                        MaestroCommand(
                            retryCommand = RetryCommand(
                                maxRetries = "3",
                                commands = listOf(
                                    MaestroCommand(
                                        tapOnElement = TapOnElementCommand(
                                            selector = ElementSelector(textRegex = "Button"),
                                        ),
                                    ),
                                ),
                                config = null,
                            ),
                        ),
                    )
                )
            }
        }

        // Attempt 1 threw MaestroException, attempt 2 succeeded
        assertThat(tapCount).isEqualTo(2)
    }

    @Test
    fun `Case 142 - no callbacks fire after cancellation`() {
        // Flow has a slow command followed by many more commands.
        // After cancellation, no onCommandStart should fire.
        val driver = driver {
            // No elements — selector will never match, so scrollUntilVisible loops forever
        }

        val startedAfterCancellation = mutableListOf<String>()
        var cancellationDetected = false

        Maestro(driver).use { maestro ->
            assertThrows<TimeoutCancellationException> {
                runBlocking {
                    withTimeout(2000) {
                        val orchestra = Orchestra(
                            maestro = maestro,
                            lookupTimeoutMs = 0L,
                            optionalLookupTimeoutMs = 0L,
                            onCommandStart = { _, cmd ->
                                if (cancellationDetected) {
                                    startedAfterCancellation.add(cmd.description())
                                }
                            },
                            onCommandFailed = { _, _, _ ->
                                cancellationDetected = true
                                Orchestra.ErrorResolution.CONTINUE
                            },
                        )

                        orchestra.runFlow(
                            listOf(
                                // Config with onFlowComplete — should NOT run on cancellation
                                MaestroCommand(
                                    applyConfigurationCommand = ApplyConfigurationCommand(
                                        config = MaestroConfig(
                                            onFlowComplete = MaestroOnFlowComplete(
                                                commands = listOf(
                                                    MaestroCommand(tapOnElement = TapOnElementCommand(selector = ElementSelector(textRegex = "cleanup"))),
                                                )
                                            )
                                        )
                                    )
                                ),
                                MaestroCommand(
                                    scrollUntilVisible = ScrollUntilVisibleCommand(
                                        selector = ElementSelector(textRegex = "Hidden"),
                                        direction = ScrollDirection.DOWN,
                                        timeout = "60000",
                                        visibilityPercentage = 100,
                                        centerElement = false,
                                    )
                                ),
                                // These should never get onCommandStart called
                                MaestroCommand(tapOnElement = TapOnElementCommand(selector = ElementSelector(textRegex = "A"))),
                                MaestroCommand(tapOnElement = TapOnElementCommand(selector = ElementSelector(textRegex = "B"))),
                                MaestroCommand(tapOnElement = TapOnElementCommand(selector = ElementSelector(textRegex = "C"))),
                            )
                        )
                    }
                }
            }

            assertThat(startedAfterCancellation).isEmpty()
            // Verify onFlowComplete commands did not execute
            driver.assertNoEvent(Event.Tap(Point(0, 0)))
        }
    }

    @Test
    fun `Case 133 - Set clipboard`() {
        // Given
        val commands = readCommands("133_setClipboard")

        val driver = driver {
            element {
                id = "inputField"
                bounds = Bounds(0, 100, 100, 200)
            }
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.InputText("Hello, Maestro!"),
            )
        )
    }

    @Test
    fun `Case 134 - Take screenshot with path`() {
        // Given
        val commands = readCommands("134_take_screenshot_with_path")

        val driver = driver {
        }

        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.TakeScreenshot,
            )
        )
        assert(File("134_screenshots/filename.png").exists())
    }

    @Test
    fun `Case 135 - Screen recording with path`() {
        // Given
        val commands = readCommands("135_screen_recording_with_path")

        val driver = driver {
        }

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure
        driver.assertEvents(
            listOf(
                Event.StartRecording,
                Event.StopRecording,
            )
        )
        assert(File("135_recordings/filename.mp4").exists())
    }

    @Test
    fun `Case 136 - Relative path in http multipart script`() {
        // Flow running a JS file which is using multipartForm which has an image as relative path from script
        val commands = readCommands("136_js_http_multi_part_requests")
        val driver = driver {}

        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }
    }

    @Test
    fun `Case 138 - Take cropped screenshot`() {
        // Given
        val commands = readCommands("138_take_cropped_screenshot")
        val boundHeight = 100
        val boundWidth = 100

        val driver = driver {
            element {
                id = "element_id"
                bounds = Bounds(0, 0, boundHeight, boundWidth)
            }
        }

        val device = driver.deviceInfo()
        val dpr = device.heightPixels / device.heightGrid

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then - takeScreenshot with bounds crops by bounds (grid) and outputs pixel dimensions (bounds * dpr)
        driver.assertEvents(listOf(Event.TakeScreenshot))
        val file = File("138_take_cropped_screenshot_with_filename.png")
        val image = ImageIO.read(file)
        assert(file.exists())
        assert(image.width == (boundWidth * dpr))
        assert(image.height == (boundHeight * dpr))
    }

    @Test
    fun `Case 137 - Shard and device env vars`() {
        // Given
        // Use the proper API parameters (deviceId, shardIndex) instead of manually setting
        // MAESTRO_SHARD_* vars, since those are now reserved internal-only variables
        val commands = readCommands(
            caseName = "137_shard_device_env_vars",
            deviceId = "test-device",
            shardIndex = 0,  // Will set MAESTRO_SHARD_ID=1, MAESTRO_SHARD_INDEX=0
        )

        val driver = driver {
        }
        driver.addInstalledApp("com.example.app")

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // No test failure - verify screenshot was created with env vars in filename
        driver.assertEvents(
            listOf(
                Event.LaunchApp(appId = "com.example.app"),
                Event.TakeScreenshot,
            )
        )
        assert(File("137_shard_device_env_vars_test-device_shard1_idx0.png").exists())
    }

    
    @Test
    fun `hideKeyboard succeeds when keyboard becomes hidden`() {
        // Given
        val commands = listOf(
            MaestroCommand(HideKeyboardCommand())
        )

        val driver = driver {}

        // When
        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then - should execute hideKeyboard command successfully
        driver.assertEvents(
            listOf(
                Event.HideKeyboard,
            )
        )
    }

    @Test
    fun `hideKeyboard throws HideKeyboardFailure when keyboard never gets hidden`() {
        // Given
        val commands = listOf(
            MaestroCommand(HideKeyboardCommand())
        )

        val driver = driver {}
        driver.keyboardRemainsVisible = true

        // When & Then
        assertThrows<MaestroException.HideKeyboardFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }

        // Verify hideKeyboard was still called
        driver.assertEvents(
            listOf(
                Event.HideKeyboard,
            )
        )
    }

    @Test
    fun `callback order should be correct for successful command in subflow`() {
        // Given
        val events = mutableListOf<CallbackEvent>()
        var sequence = 0
        val subflowCommand = MaestroCommand(BackPressCommand())
        val runFlowCommand = RunFlowCommand(
            commands = listOf(subflowCommand),
            condition = null,
            sourceDescription = null,
            config = null,
            label = null,
            optional = false,
        )
        val commands = listOf(MaestroCommand(runFlowCommand))

        val orchestra = createOrchestraWithCallbacks(events) { sequence++ }

        // When
        runBlocking {
            orchestra.runFlow(commands)
        }

        // Then
        // Expected order: onCommandStart -> onCommandMetadataUpdate -> onCommandComplete
        // For subflow, verify the critical ordering is maintained for each command
        // (subflow execution includes both RunFlowCommand and subflow command events)
        val commandIndexes = events.map { it.commandIndex }.distinct()
        for (cmdIndex in commandIndexes) {
            val cmdEvents = events.filter { it.commandIndex == cmdIndex }
            assertThat(cmdEvents.map { it.type }).containsExactly(
                "onCommandStart",
                "onCommandMetadataUpdate",
                "onCommandComplete"
            ).inOrder()
        }
    }

    @Test
    fun `callback order should be correct for successful command in main flow`() {
        // Given
        val events = mutableListOf<CallbackEvent>()
        var sequence = 0
        val command = MaestroCommand(BackPressCommand())
        val commands = listOf(command)

        val orchestra = createOrchestraWithCallbacks(events) { sequence++ }

        // When
        runBlocking {
          orchestra.runFlow(commands)
        }

        // Then
        // Expected order: onCommandStart -> onCommandMetadataUpdate -> onCommandComplete
        val commandEvents = events.filter { it.commandIndex == 0 }
        assertThat(commandEvents.map { it.type }).containsExactly(
            "onCommandStart",
            "onCommandMetadataUpdate",
            "onCommandComplete"
        ).inOrder()
    }

    @Test
    fun `callback order should be correct for failed command in main flow`() {
        // Given
        val events = mutableListOf<CallbackEvent>()
        var sequence = 0
        // Use an assertion that will fail (element doesn't exist)
        val command = MaestroCommand(
            AssertConditionCommand(
                condition = Condition(
                    visible = ElementSelector(
                        idRegex = "non_existent_element"
                    )
                )
            )
        )
        val commands = listOf(command)

        val orchestra = createOrchestraWithCallbacks(events) { sequence++ }

        // When
        runBlocking {
            try {
                orchestra.runFlow(commands)
            } catch (e: Throwable) {
                // Expected to fail, ignore the exception
            }
        }

        // Then
        // Expected order: onCommandStart -> onCommandMetadataUpdate -> onCommandFailed
        val commandEvents = events.filter { it.commandIndex == 0 }
        assertThat(commandEvents.map { it.type }).containsExactly(
            "onCommandStart",
            "onCommandMetadataUpdate",
            "onCommandFailed"
        ).inOrder()
    }

    private data class CallbackEvent(
        val type: String,
        val commandIndex: Int,
        val sequence: Int
    )

    private fun createOrchestraWithCallbacks(
        events: MutableList<CallbackEvent>,
        getSequence: () -> Int,
    ): Orchestra {
        val driver = FakeDriver()
        driver.setLayout(FakeLayoutElement())
        driver.open()
        val maestro = Maestro(driver)

        // Track unique command index that increments for each command start
        // This ensures subflow commands get different indices than parent flow commands
        var uniqueCommandIndex = -1
        // Use a stack to track active commands (handles nested commands that reuse Orchestra indices)
        val activeCommandStack = mutableListOf<Int>()

        return Orchestra(
            maestro = maestro,
            lookupTimeoutMs = 0L,
            optionalLookupTimeoutMs = 0L,
            onCommandStart = { _, _ ->
                uniqueCommandIndex++
                activeCommandStack.add(uniqueCommandIndex)
                events.add(CallbackEvent("onCommandStart", uniqueCommandIndex, getSequence()))
            },
            onCommandMetadataUpdate = { _, _ ->
                // Use the most recent active command (top of stack)
                val uniqueIndex = activeCommandStack.lastOrNull() ?: 0
                events.add(CallbackEvent("onCommandMetadataUpdate", uniqueIndex, getSequence()))
            },
            onCommandComplete = { _, _ ->
                // Pop the most recent command from the stack (LIFO for nested commands)
                val uniqueIndex = activeCommandStack.removeLastOrNull() ?: 0
                events.add(CallbackEvent("onCommandComplete", uniqueIndex, getSequence()))
            },
            onCommandFailed = { _, _, _ ->
                // Pop the most recent command from the stack (LIFO for nested commands)
                val uniqueIndex = activeCommandStack.removeLastOrNull() ?: 0
                events.add(CallbackEvent("onCommandFailed", uniqueIndex, getSequence()))
                Orchestra.ErrorResolution.FAIL
            },
            onCommandWarned = { _, _ ->
                // Use the most recent active command (top of stack)
                val uniqueIndex = activeCommandStack.lastOrNull() ?: 0
                events.add(CallbackEvent("onCommandWarned", uniqueIndex, getSequence()))
            },
            onCommandSkipped = { _, _ ->
                // Pop the most recent command from the stack (LIFO for nested commands)
                val uniqueIndex = activeCommandStack.removeLastOrNull() ?: 0
                events.add(CallbackEvent("onCommandSkipped", uniqueIndex, getSequence()))
            },
        )
    }

    @Test
    fun `transport death is raised as infra, never routed through onCommandFailed`() {
        // Given a driver whose command dies with a transport failure
        val driver = driver {}
        driver.commandError = DeviceUnreachableException("backPress", RuntimeException("broken pipe"))
        val commands = listOf(MaestroCommand(BackPressCommand()))

        var onCommandFailedCalled = false

        // When / Then: the transport death propagates untouched — not swallowed into a boolean, and
        // never reported through onCommandFailed (the customer command-failure path).
        Maestro(driver).use { maestro ->
            assertThrows<DeviceUnreachableException> {
                runBlocking {
                    orchestra(maestro, onCommandFailed = { _, _, _ ->
                        onCommandFailedCalled = true
                        Orchestra.ErrorResolution.FAIL
                    }).runFlow(commands)
                }
            }
        }
        assertThat(onCommandFailedCalled).isFalse()
    }

    @Test
    fun `non-device command error is routed through onCommandFailed so the run step is marked`() {
        // onCommandFailed is how the worker marks the failing step (CommandStatus.FAILED) and captures its
        // hierarchy. Only a transport death (DeviceConnectionException) skips it — a dead device can't serve
        // a capture. Every other failure (a device op-failure or an unexpected error) must still reach
        // onCommandFailed so the step is marked; the worker's callback rethrows, so it still propagates and
        // the worker classifies it. Marking the step is the side effect we need here.
        val driver = driver {}
        driver.commandError = RuntimeException("device operation failed — not a transport death")
        val commands = listOf(MaestroCommand(BackPressCommand()))

        var onCommandFailedCalled = false

        Maestro(driver).use { maestro ->
            runBlocking {
                orchestra(maestro, onCommandFailed = { _, _, _ ->
                    onCommandFailedCalled = true
                    Orchestra.ErrorResolution.FAIL
                }).runFlow(commands)
            }
        }
        assertThat(onCommandFailedCalled).isTrue()
    }

    @Test
    fun `device death during launchApp escapes as infra, not wrapped as UnableToLaunchApp`() {
        // launchApp/clearState/setPermissions run during setup. A device death here used to be
        // swallowed by `catch (Exception)` and re-thrown as MaestroException.UnableToLaunchApp — a
        // customer test error. It must escape as the typed transport exception (infra), untouched.
        val driver = driver {}
        driver.addInstalledApp("com.example.app")
        driver.launchError = DeviceUnreachableException("launchApp", RuntimeException("broken pipe"))
        val commands = listOf(MaestroCommand(LaunchAppCommand(appId = "com.example.app")))

        var onCommandFailedCalled = false

        Maestro(driver).use { maestro ->
            val thrown = assertThrows<DeviceUnreachableException> {
                runBlocking {
                    orchestra(maestro, onCommandFailed = { _, _, _ ->
                        onCommandFailedCalled = true
                        Orchestra.ErrorResolution.FAIL
                    }).runFlow(commands)
                }
            }
            // Pin the contract at the base type: the whole DeviceConnectionException family escapes
            // (this just happens to be the Unreachable subtype), and it is never a MaestroException.
            assertThat(thrown).isInstanceOf(DeviceConnectionException::class.java)
            assertThat(thrown).isNotInstanceOf(MaestroException::class.java)
        }
        assertThat(onCommandFailedCalled).isFalse()
    }

    @Test
    fun `device death reports the running command as failed to listeners, so commands_json does not leave it RUNNING`() {
        // The CLI fails the flow on a device death, so the bundle must not show its last command as still running.
        val driver = driver {}
        driver.addInstalledApp("com.example.app")
        driver.launchError = DeviceUnreachableException("launchApp", RuntimeException("broken pipe"))
        val commands = listOf(MaestroCommand(LaunchAppCommand(appId = "com.example.app")))

        val outcomes = mutableListOf<CommandOutcome>()
        val recorder = object : OrchestraListener {
            override fun onCommandFinished(cmd: MaestroCommand, outcome: CommandOutcome, startedAt: Long, finishedAt: Long) {
                outcomes += outcome
            }
        }
        var onCommandFailedCalled = false

        Maestro(driver).use { maestro ->
            assertThrows<DeviceUnreachableException> {
                runBlocking {
                    Orchestra(
                        maestro,
                        lookupTimeoutMs = 0L,
                        optionalLookupTimeoutMs = 0L,
                        listeners = listOf(recorder),
                        onCommandFailed = { _, _, _ ->
                            onCommandFailedCalled = true
                            Orchestra.ErrorResolution.FAIL
                        },
                    ).runFlow(commands)
                }
            }
        }

        val outcome = outcomes.single()
        assertThat(outcome).isInstanceOf(CommandOutcome.Failed::class.java)
        assertThat((outcome as CommandOutcome.Failed).error).isInstanceOf(DeviceUnreachableException::class.java)
        assertThat(onCommandFailedCalled).isFalse()
    }

    @Test
    fun `device death inside runFlow reports the subflow step and its runFlow as failed`() {
        val driver = driver {}
        driver.addInstalledApp("com.example.app")
        driver.launchError = DeviceUnreachableException("launchApp", RuntimeException("broken pipe"))
        val launch = MaestroCommand(LaunchAppCommand(appId = "com.example.app"))
        val runFlow = MaestroCommand(RunFlowCommand(commands = listOf(launch), config = null))

        val outcomes = mutableMapOf<MaestroCommand, CommandOutcome>()
        val recorder = object : OrchestraListener {
            override fun onCommandFinished(cmd: MaestroCommand, outcome: CommandOutcome, startedAt: Long, finishedAt: Long) {
                outcomes[cmd] = outcome
            }
        }

        Maestro(driver).use { maestro ->
            assertThrows<DeviceUnreachableException> {
                runBlocking {
                    Orchestra(maestro, lookupTimeoutMs = 0L, optionalLookupTimeoutMs = 0L, listeners = listOf(recorder))
                        .runFlow(listOf(runFlow))
                }
            }
        }

        assertThat(outcomes.keys).containsExactly(launch, runFlow)
        assertThat(outcomes.values.all { it is CommandOutcome.Failed }).isTrue()
    }

    @Test
    fun `optional launchApp of a not-installed app is warned, not failed`() {
        // "app not installed" must surface as a MaestroException so an `optional: true` launchApp is
        // downgraded to a warning instead of failing the flow. The driver (FakeDriver and AndroidDriver
        // alike) throws MaestroException.UnableToLaunchApp here — a raw exception would bypass the
        // optional handling and fail the flow (regression in e2e flow commands_optional_tournee).
        val driver = driver {} // "non.existent.app.id" is not in installedApps -> launchApp throws
        val commands = listOf(
            MaestroCommand(LaunchAppCommand(appId = "non.existent.app.id", optional = true))
        )

        var onCommandWarnedCalled = false
        var onCommandFailedCalled = false

        Maestro(driver).use { maestro ->
            val result = runBlocking {
                Orchestra(
                    maestro,
                    lookupTimeoutMs = 0L,
                    optionalLookupTimeoutMs = 0L,
                    onCommandWarned = { _, _ -> onCommandWarnedCalled = true },
                    onCommandFailed = { _, _, _ ->
                        onCommandFailedCalled = true
                        Orchestra.ErrorResolution.FAIL
                    },
                ).runFlow(commands)
            }
            assertThat(result.success).isTrue()
        }
        assertThat(onCommandWarnedCalled).isTrue()
        assertThat(onCommandFailedCalled).isFalse()
    }

    @Test
    fun `Case 162 - baseEnv is readable everywhere in a flow`() {
        // Given
        val commands = readCommands("162_base_env")
        val driver = driver {}
        val startedCommands = mutableListOf<List<MaestroCommand>>()

        // When
        Maestro(driver).use {
            val orchestra = Orchestra(
                it,
                lookupTimeoutMs = 0L,
                optionalLookupTimeoutMs = 0L,
                onFlowStart = { flowCommands -> startedCommands += flowCommands },
                baseEnv = mapOf("RUN_LABEL" to "abc"),
            )
            runBlocking {
                orchestra.runFlow(commands)
                orchestra.runFlow(commands)
            }
        }

        // Then
        val typedPerRun = listOf("start", "top", "sub", "retry", "repeat", "script", "complete")
            .map { place -> Event.InputText("$place abc") }
        driver.assertEvents(typedPerRun + typedPerRun)
        // No command is added for baseEnv, so step indices are unchanged
        assertThat(startedCommands).containsExactly(commands, commands)
    }

    @Test
    fun `Case 162 - flow env overrides baseEnv`() {
        // Given
        val commands = readCommands("162_base_env_overridden")
        val driver = driver {}

        // When
        Maestro(driver).use {
            val orchestra = Orchestra(
                it,
                lookupTimeoutMs = 0L,
                optionalLookupTimeoutMs = 0L,
                baseEnv = mapOf("RUN_LABEL" to "abc"),
            )
            runBlocking {
                orchestra.runFlow(commands)
            }
        }

        // Then
        driver.assertEvents(listOf(Event.InputText("from-flow")))
    }

    private fun orchestra(
        maestro: Maestro,
    ) = Orchestra(
        maestro,
        lookupTimeoutMs = 0L,
        optionalLookupTimeoutMs = 0L,
    )

    private fun orchestra(
        maestro: Maestro,
        onCommandMetadataUpdate: (MaestroCommand, Orchestra.CommandMetadata) -> Unit = { _, _ -> },
    ) = Orchestra(
        maestro,
        lookupTimeoutMs = 0L,
        optionalLookupTimeoutMs = 0L,
        onCommandMetadataUpdate = onCommandMetadataUpdate,
    )

    private fun orchestra(
        maestro: Maestro,
        onCommandFailed: (Int, MaestroCommand, Throwable) -> Orchestra.ErrorResolution,
    ) = Orchestra(
        maestro,
        lookupTimeoutMs = 0L,
        optionalLookupTimeoutMs = 0L,
        onCommandFailed = onCommandFailed,
    )

    private fun driver(builder: FakeLayoutElement.() -> Unit): FakeDriver {
        val driver = FakeDriver()
        driver.setLayout(FakeLayoutElement().apply { builder() })
        driver.open()
        return driver
    }

    @Test
    fun `jsEngine is closed after runFlow completes`() {
        // Given
        val driver = driver {}
        var closeCalled = false

        Maestro(driver).use { maestro ->
            val orchestra = Orchestra(
                maestro,
                lookupTimeoutMs = 0L,
                optionalLookupTimeoutMs = 0L,
                jsEngineFactory = { config ->
                    val real = GraalJsEngine(platform = "android")
                    object : JsEngine by real {
                        override fun close() {
                            closeCalled = true
                            real.close()
                        }
                    }
                },
            )

            // When
            runBlocking {
                orchestra.runFlow(listOf(MaestroCommand(BackPressCommand())))
            }
        }

        // Then
        assertThat(closeCalled).isTrue()
    }

    @Test
    fun `Case 143 - Maestro cancellation works even when device IO blocks`() {
        // Simulates a frozen device where contentDescriptor blocks forever.
        // Maestro uses runInterruptible which interrupts the blocked thread
        // on cancellation, so withTimeout returns promptly.
        val blockingLatch = java.util.concurrent.CountDownLatch(1)

        val driver = object : FakeDriver() {
            override fun contentDescriptor(excludeKeyboardElements: Boolean): maestro.TreeNode {
                blockingLatch.await() // blocks forever (interruptible)
                return super.contentDescriptor(excludeKeyboardElements)
            }
        }
        driver.setLayout(FakeLayoutElement())
        driver.open()

        Maestro(driver).use { maestro ->
            val elapsedMs = kotlin.system.measureTimeMillis {
                try {
                    runBlocking(Dispatchers.Default) {
                        withTimeout(2000) {
                            val orchestra = Orchestra(
                                maestro,
                                lookupTimeoutMs = 0L,
                                optionalLookupTimeoutMs = 0L,
                            )

                            orchestra.runFlow(
                                listOf(
                                    MaestroCommand(
                                        assertConditionCommand = AssertConditionCommand(
                                            condition = Condition(visible = ElementSelector(textRegex = "anything")),
                                        )
                                    ),
                                )
                            )
                        }
                    }
                } catch (e: TimeoutCancellationException) {
                    // Expected — timeout fired, runInterruptible interrupted the blocked thread
                }
            }

            // Should complete in ~2s (timeout), not hang forever
            assertThat(elapsedMs).isLessThan(10000)
        }
    }

    @Test
    fun `Case 145 - tap after scrollUntilVisible lands on settled element position (MA-4124)`() {
        // Repro for MA-4124: on iOS, scrollUntilVisible can return while the scroll view
        // is still decelerating from momentum. During slow deceleration the screen-static
        // check reports "static" (consecutive screenshots look near-identical), the
        // iOS-style waitForAppToSettle returns null, and the tap is aimed using the
        // hierarchy captured mid-deceleration, landing where the element used to be.
        val root = FakeLayoutElement()
        val target = root.element {
            text = "Confirm"
            // Starts just below the visible screen (heightGrid = 960)
            bounds = Bounds(220, 1100, 320, 1160)
        }

        // One swipe translates content by -300; momentum then keeps drifting content up
        // by 12 more units on every subsequent screen observation, for 14 steps total.
        val driver = DeceleratingIosFakeDriver(root, driftStepPx = -12, driftStepsPerSwipe = 14)
        driver.open()

        Maestro(driver).use { maestro ->
            runBlocking {
                orchestra(maestro).runFlow(
                    listOf(
                        MaestroCommand(
                            scrollUntilVisible = ScrollUntilVisibleCommand(
                                selector = ElementSelector(textRegex = "Confirm"),
                                direction = ScrollDirection.DOWN,
                                timeout = "10000",
                                visibilityPercentage = 100,
                                centerElement = false,
                            )
                        ),
                        MaestroCommand(
                            tapOnElement = TapOnElementCommand(
                                selector = ElementSelector(textRegex = "Confirm"),
                            )
                        ),
                    )
                )
            }
        }

        // Sanity: the scroll actually happened.
        driver.assertAnyEvent { it is Event.SwipeElementWithDirection }

        // The tap must have been aimed at the element's settled position, not at the
        // position from the stale mid-deceleration hierarchy snapshot.
        val settledBounds = checkNotNull(target.bounds) {
            "Target element lost its bounds during the flow"
        }
        val tapPoint = checkNotNull(driver.lastTapPoint) {
            "No tap was delivered to the driver"
        }
        assertWithMessage(
            "Tap after scrollUntilVisible was aimed at $tapPoint, outside the settled " +
                "element position $settledBounds: the tap used a mid-deceleration " +
                "hierarchy snapshot instead of the settled one"
        ).that(settledBounds.contains(tapPoint.x, tapPoint.y)).isTrue()
    }

    @Test
    fun `Case 146 - tap not preceded by a scroll skips element stabilisation (MA-4135)`() {
        // iOS waitForAppToSettle returns null even on a settled screen, so MA-4124 re-stabilised
        // every tap (two extra fetches each), regressing long flows. A tap with no scroll before it
        // trusts the pre-wait hierarchy and skips the stabilisation loop.
        val root = FakeLayoutElement()
        val target = root.element {
            text = "Confirm"
            bounds = Bounds(220, 400, 320, 460)
        }
        val driver = StaticNullSettleFakeDriver(root)
        driver.open()

        Maestro(driver).use { maestro ->
            runBlocking {
                orchestra(maestro).runFlow(
                    listOf(
                        MaestroCommand(
                            tapOnElement = TapOnElementCommand(selector = ElementSelector(textRegex = "Confirm"))
                        ),
                    )
                )
            }
        }

        val bounds = checkNotNull(target.bounds) { "Target element lost its bounds" }
        val tap = checkNotNull(driver.lastTapPoint) { "No tap was delivered to the driver" }
        assertThat(bounds.contains(tap.x, tap.y)).isTrue()
        // Only findElement observes the screen; the stabilisation loop is skipped. Re-stabilising
        // unconditionally (the MA-4124 regression) would add fetches here.
        assertWithMessage("no-scroll tap observed the hierarchy ${driver.contentDescriptorCount} times")
            .that(driver.contentDescriptorCount).isEqualTo(1)
    }

    @Test
    fun `Case 147 - a tap between a scroll and the target clears the scroll hint (MA-4135)`() {
        // The scroll hint must be consumed by the *next* tap of any kind. A coordinate tap between
        // a scroll and an element tap absorbs it, so the element tap (no longer the tap that
        // immediately follows the scroll) skips stabilisation instead of leaking a stale hint.
        val root = FakeLayoutElement()
        val target = root.element {
            text = "Confirm"
            bounds = Bounds(220, 400, 320, 460)
        }
        val driver = StaticNullSettleFakeDriver(root)
        driver.open()

        Maestro(driver).use { maestro ->
            runBlocking {
                orchestra(maestro).runFlow(
                    listOf(
                        MaestroCommand(swipeCommand = SwipeCommand(direction = SwipeDirection.UP)),
                        MaestroCommand(tapOnPointV2Command = TapOnPointV2Command(point = "10,10")),
                        MaestroCommand(
                            tapOnElement = TapOnElementCommand(selector = ElementSelector(textRegex = "Confirm"))
                        ),
                    )
                )
            }
        }

        // Observations: the coordinate tap fetches once, the element tap fetches once (findElement)
        // and does NOT stabilise — proving the coordinate tap cleared the scroll hint. A leaked hint
        // would stabilise the element tap and add two fetches (total 4).
        assertWithMessage("element tap after an intervening coordinate tap should not stabilise")
            .that(driver.contentDescriptorCount).isEqualTo(2)
    }

    @Test
    fun `Case 148 - tap after a bare swipe stabilises via the general-swipe path (MA-4124)`() {
        // The general swipe() also sets the scroll hint, so a tap after a plain SwipeCommand still
        // waits out deceleration and lands on the settled position (not the swipe(uiElement) path
        // Case 145 covers).
        val root = FakeLayoutElement()
        val target = root.element {
            text = "Confirm"
            bounds = Bounds(220, 400, 320, 460)
        }
        val driver = DeceleratingIosFakeDriver(root, driftStepPx = -12, driftStepsPerSwipe = 14)
        driver.open()

        Maestro(driver).use { maestro ->
            runBlocking {
                orchestra(maestro).runFlow(
                    listOf(
                        MaestroCommand(swipeCommand = SwipeCommand(direction = SwipeDirection.DOWN)),
                        MaestroCommand(
                            tapOnElement = TapOnElementCommand(selector = ElementSelector(textRegex = "Confirm"))
                        ),
                    )
                )
            }
        }

        // Sanity: the swipe actually reached the driver, so the test can't pass on a static screen.
        driver.assertAnyEvent { it is Event.SwipeWithDirection }

        val settledBounds = checkNotNull(target.bounds) { "Target element lost its bounds" }
        val tapPoint = checkNotNull(driver.lastTapPoint) { "No tap was delivered to the driver" }
        assertWithMessage(
            "tap after a bare swipe was aimed at $tapPoint, outside the settled position $settledBounds"
        ).that(settledBounds.contains(tapPoint.x, tapPoint.y)).isTrue()
    }

    @Test
    fun `Case 149 - childOf selector polls fresh hierarchy for deferred child`() {
        val commands = readCommands("149_child_of_selector_deferred")

        var callCount = 0
        val driver = driver {
            element {
                text = "parent"
                bounds = Bounds(0, 0, 200, 200)
                element {
                    // Text only matches selector on 2nd+ hierarchy fetch,
                    // simulating a child whose attributes are set asynchronously.
                    mutatingText = { if (callCount++ == 0) "not_yet" else "target_text" }
                    bounds = Bounds(10, 10, 190, 50)
                }
            }
        }

        Maestro(driver).use {
            runBlocking {
                Orchestra(
                    it,
                    lookupTimeoutMs = 2000L,
                    optionalLookupTimeoutMs = 500L,
                ).runFlow(commands)
            }
        }

        driver.assertNoInteraction()
    }

    @Test
    fun `Case 150 - childOf selector polls fresh hierarchy for deferred parent`() {
        val commands = readCommands("150_child_of_selector_deferred_parent")

        var callCount = 0
        val driver = driver {
            element {
                // Parent only matches the childOf selector on 2nd+ hierarchy fetch,
                // simulating a parent that is still rendering when the command starts.
                mutatingText = { if (callCount++ == 0) "not_yet" else "parent" }
                bounds = Bounds(0, 0, 200, 200)
                element {
                    text = "target_text"
                    bounds = Bounds(10, 10, 190, 50)
                }
            }
        }

        Maestro(driver).use {
            runBlocking {
                Orchestra(
                    it,
                    lookupTimeoutMs = 2000L,
                    optionalLookupTimeoutMs = 500L,
                ).runFlow(commands)
            }
        }

        driver.assertNoInteraction()
    }

    @Test
    fun `Case 151 - Directional swipe on element with relative point`() {
        val commands = readCommands("151_swipe_from_element_point")
        // left,top,right,bottom → Bounds(x=0,y=0,width=100,height=200); 50%,85% → (50, 170)
        val driver = driver {
            element {
                text = "swiping element"
                bounds = Bounds(0, 0, 100, 200)
            }
        }

        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        driver.assertHasEvent(
            Event.SwipeElementWithDirection(
                Point(50, 170),
                SwipeDirection.RIGHT,
                400
            )
        )
    }

    @Test
    fun `Case 152 - dark mode`() {
        val commands = readCommands("152_dark_mode")
        val driver = driver { }

        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }

        // Then
        // enabled -> disabled -> toggled = enabled
        assertThat(driver.isDarkModeEnabled()).isTrue()
    }

    @Test
    fun `Case 153 - assertDarkMode and assertLightMode pass when state matches`() {
        val commands = readCommands("153_assert_dark_light_mode_pass")
        val driver = driver { }

        Maestro(driver).use {
            runBlocking {
                orchestra(it).runFlow(commands)
            }
        }
    }

    @Test
    fun `Case 154 - assertDarkMode fails when device is in light mode`() {
        val commands = readCommands("154_assert_dark_mode_fail")
        val driver = driver { } // darkMode defaults to false

        assertThrows<MaestroException.AssertionFailure> {
            Maestro(driver).use {
                runBlocking {
                    orchestra(it).runFlow(commands)
                }
            }
        }
    }

    @Test
    fun `optional assertDarkMode is warned, not failed`() {
        val driver = driver { } // darkMode defaults to false
        val commands = listOf(
            MaestroCommand(AssertDarkModeCommand(optional = true))
        )

        var onCommandWarnedCalled = false
        var onCommandFailedCalled = false

        Maestro(driver).use { maestro ->
            val result = runBlocking {
                Orchestra(
                    maestro,
                    lookupTimeoutMs = 0L,
                    optionalLookupTimeoutMs = 0L,
                    onCommandWarned = { _, _ -> onCommandWarnedCalled = true },
                    onCommandFailed = { _, _, _ ->
                        onCommandFailedCalled = true
                        Orchestra.ErrorResolution.FAIL
                    },
                ).runFlow(commands)
            }
            assertThat(result.success).isTrue()
        }
        assertThat(onCommandWarnedCalled).isTrue()
        assertThat(onCommandFailedCalled).isFalse()
    }

    @Test
    fun `optional command with an unparseable numeric field fails hard, not warned`() {
        // A bad numeric field is a flow-authoring/syntax error, so it must fail the command even on an
        // optional command, unlike a genuine command failure (e.g. element not found) which is warned.
        val driver = driver {
            element {
                text = "Foo"
                bounds = Bounds(0, 0, 100, 100)
            }
        }
        val commands = listOf(
            MaestroCommand(
                tapOnElement = TapOnElementCommand(
                    selector = ElementSelector(textRegex = "Foo", index = "undefined"),
                    optional = true,
                )
            )
        )

        var onCommandWarnedCalled = false
        var onCommandFailedCalled = false

        Maestro(driver).use { maestro ->
            val result = runBlocking {
                Orchestra(
                    maestro,
                    lookupTimeoutMs = 0L,
                    optionalLookupTimeoutMs = 0L,
                    onCommandWarned = { _, _ -> onCommandWarnedCalled = true },
                    onCommandFailed = { _, _, _ ->
                        onCommandFailedCalled = true
                        Orchestra.ErrorResolution.FAIL
                    },
                ).runFlow(commands)
            }
            assertThat(result.success).isFalse()
        }
        assertThat(onCommandFailedCalled).isTrue()
        assertThat(onCommandWarnedCalled).isFalse()
    }

    private fun readCommands(
        caseName: String,
        deviceId: String? = null,
        shardIndex: Int? = null,
        withEnv: () -> Map<String, String> = { emptyMap() },
    ): List<MaestroCommand> {
        val resource = javaClass.classLoader.getResource("$caseName.yaml")
            ?: throw IllegalArgumentException("File $caseName.yaml not found")
        val flowPath = Paths.get(resource.toURI())
        return YamlCommandReader.readCommands(flowPath)
            .withEnv(withEnv().withDefaultEnvVars(flowPath.toFile(), deviceId, shardIndex))
    }
}

/**
 * Fake driver that mimics the iOS driver's behaviour around scroll momentum (MA-4124).
 *
 * After a swipe gesture ends, an iOS scroll view keeps decelerating:
 *
 * - every subsequent observation of the screen (view-hierarchy fetch or settle check)
 *   sees content that has drifted a little further;
 * - during slow deceleration two consecutive screenshots differ by less than the
 *   similarity threshold, so the iOS static-screen settle check "passes" while content
 *   is still moving; mirroring IOSDriver.waitForAppToSettle, this driver then
 *   returns null so that callers fall back to the hierarchy captured earlier;
 * - by the time a tap gesture is physically delivered, deceleration has finished.
 *
 * Drift is consumed per screen observation rather than per unit of wall-clock time, which
 * keeps the test deterministic but couples it to how often production code observes the
 * screen: if hierarchy fetching ever calls contentDescriptor more than once per
 * observation, the step counts here need revisiting.
 */
private class DeceleratingIosFakeDriver(
    private val root: FakeLayoutElement,
    private val driftStepPx: Int,
    private val driftStepsPerSwipe: Int,
) : FakeDriver() {

    private var remainingDriftSteps = 0

    /** FakeDriver's event list is private; captured so the assertion can print the point. */
    var lastTapPoint: Point? = null
        private set

    init {
        setLayout(root)
    }

    override fun swipe(elementPoint: Point, direction: SwipeDirection, durationMs: Long) {
        super.swipe(elementPoint, direction, durationMs)
        // The gesture has ended, but the scroll view keeps moving with momentum.
        remainingDriftSteps = driftStepsPerSwipe
    }

    override fun swipe(swipeDirection: SwipeDirection, durationMs: Long) {
        super.swipe(swipeDirection, durationMs)
        remainingDriftSteps = driftStepsPerSwipe
    }

    override fun contentDescriptor(excludeKeyboardElements: Boolean): maestro.TreeNode {
        driftOneStep()
        return super.contentDescriptor(excludeKeyboardElements)
    }

    override fun waitForAppToSettle(
        initialHierarchy: maestro.ViewHierarchy?,
        appId: String?,
        timeoutMs: Int?,
    ): maestro.ViewHierarchy? {
        // Mirrors IOSDriver.waitForAppToSettle during slow deceleration: the screen-static
        // check false-positives (consecutive screenshots look near-identical), so the driver
        // returns null without a settled hierarchy. The check observes the still-moving
        // screen once, consuming one drift step.
        driftOneStep()
        return null
    }

    override fun tap(point: Point) {
        // By the time the tap is physically delivered, deceleration has completed.
        while (remainingDriftSteps > 0) {
            driftOneStep()
        }
        lastTapPoint = point
        super.tap(point)
    }

    private fun driftOneStep() {
        if (remainingDriftSteps <= 0) return
        remainingDriftSteps--
        translateAll(root, driftStepPx)
    }

    private fun translateAll(element: FakeLayoutElement, dy: Int) {
        element.bounds = element.bounds?.translate(y = dy)
        element.children.forEach { translateAll(it, dy) }
    }
}

/**
 * Fake iOS driver on a static screen (MA-4135): [waitForAppToSettle] returns null even though
 * nothing moves. Counts hierarchy observations so a test can assert a tap does not spin the
 * stabilisation loop when there is nothing to stabilise.
 */
private class StaticNullSettleFakeDriver(
    root: FakeLayoutElement,
) : FakeDriver() {

    var contentDescriptorCount = 0
        private set

    /** FakeDriver's event list is private; captured so the assertion can print the point. */
    var lastTapPoint: Point? = null
        private set

    init {
        setLayout(root)
    }

    override fun contentDescriptor(excludeKeyboardElements: Boolean): maestro.TreeNode {
        contentDescriptorCount++
        return super.contentDescriptor(excludeKeyboardElements)
    }

    override fun waitForAppToSettle(
        initialHierarchy: maestro.ViewHierarchy?,
        appId: String?,
        timeoutMs: Int?,
    ): maestro.ViewHierarchy? = null

    override fun tap(point: Point) {
        lastTapPoint = point
        super.tap(point)
    }
}
