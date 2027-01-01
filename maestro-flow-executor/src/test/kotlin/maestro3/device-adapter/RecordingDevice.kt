package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.ActionEvidence
import dev.mobile.devicecore.prototype.api.Actionability
import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.Crash
import dev.mobile.devicecore.prototype.api.Device
import dev.mobile.devicecore.prototype.api.Display
import dev.mobile.devicecore.prototype.api.ElementEvidence
import dev.mobile.devicecore.prototype.api.EvidenceSource
import dev.mobile.devicecore.prototype.api.FingerDirection
import dev.mobile.devicecore.prototype.api.FoundVia
import dev.mobile.devicecore.prototype.api.ImageFormat
import dev.mobile.devicecore.prototype.api.Keyboard
import dev.mobile.devicecore.prototype.api.LaunchOptions
import dev.mobile.devicecore.prototype.api.Orientation
import dev.mobile.devicecore.prototype.api.Outcome
import dev.mobile.devicecore.prototype.api.PresentState
import dev.mobile.devicecore.prototype.api.Resolution
import dev.mobile.devicecore.prototype.api.ResolvedChannel
import dev.mobile.devicecore.prototype.api.Screen
import dev.mobile.devicecore.prototype.api.ScreenPoint
import dev.mobile.devicecore.prototype.api.ScreenRead
import dev.mobile.devicecore.prototype.api.Screenshot
import dev.mobile.devicecore.prototype.api.SelectorWithState
import dev.mobile.devicecore.prototype.api.Signal
import dev.mobile.devicecore.prototype.api.Sourced
import dev.mobile.devicecore.prototype.api.State
import dev.mobile.devicecore.prototype.api.StateEvidence
import dev.mobile.devicecore.prototype.api.StateOutcome
import maestro.flowexecutor.maestro3.behavior.PNG_1X1
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A device-core `Device` that keeps the calls made on it and answers each with what the test set. device-core
 * publishes no fake of its own. A member that is not overridden here is device-core's default, which throws
 * `NotImplementedError`.
 *
 * With nothing set, every tap and every typing acts, every wait reaches its state, the app launches and has not
 * crashed, a screenshot is a PNG of one pixel, the display is one device coordinate wide and high, so that a
 * device coordinate is a pixel, and the screen holds no elements.
 */
class RecordingDevice : Device {
    private val recorded = CopyOnWriteArrayList<String>()

    /**
     * The calls made, in order, each as it would be written: `screen.tap(<the element or the point>)`,
     * `screen.waitFor(<the element>)`, `keyboard.type(hello)`, `launchApp(com.example)`, `screen.screenshot()`,
     * `screen.display()`, `screen.elements()`, `crashOrNull(com.example)`. An element or a point is written as its `toString()`.
     */
    val calls: List<String>
        get() = recorded.toList()

    /** What a tap on an element answers. Like every answer below, it can throw, or suspend until it is cancelled. */
    var tapAnswers: suspend (SelectorWithState<PresentState>) -> ActionEvidence = { acted(it.toString()) }

    /** What a wait answers. */
    var waitAnswers: suspend (SelectorWithState<State>) -> StateEvidence = { reached(it.toString()) }

    /** What typing a text answers. */
    var typeAnswers: suspend (String) -> ActionEvidence = { acted("keyboard") }

    /** What a tap at a point answers. */
    var pointTapAnswers: suspend (ScreenPoint) -> ActionEvidence = { acted(it.toString()) }

    /** What `launchApp` does. */
    var launchAnswers: suspend (AppId) -> Unit = {}

    /** What `crashOrNull` answers. */
    var crashAnswers: suspend (AppId) -> Crash? = { null }

    /** What `screen.screenshot()` answers. */
    var screenshotAnswers: suspend () -> Screenshot = { Screenshot(PNG_1X1, ImageFormat.PNG, widthPx = 1, heightPx = 1) }

    /** What `screen.display()` answers: the display's size in device coordinates. */
    var displayAnswers: suspend () -> Display = { Display(width = 1, height = 1, orientation = Orientation.PORTRAIT) }

    /** What `screen.elements()` answers. */
    var elementsAnswers: suspend () -> ScreenRead = { ScreenRead.Elements(emptyList()) }

    override val screen: Screen = RecordingScreen()

    override suspend fun launchApp(appId: AppId, options: LaunchOptions.() -> Unit) {
        recorded += "launchApp(${appId.value})"
        launchAnswers(appId)
    }

    override suspend fun openLink(url: String) {
        recorded += "openLink($url)"
    }

    override suspend fun stopApp(appId: AppId) {
        recorded += "stopApp(${appId.value})"
    }

    override suspend fun crashOrNull(appId: AppId): Crash? {
        recorded += "crashOrNull(${appId.value})"
        return crashAnswers(appId)
    }

    private inner class RecordingScreen : Screen {
        override val keyboard: Keyboard = object : Keyboard {
            override suspend fun type(text: String): ActionEvidence {
                recorded += "keyboard.type($text)"
                return typeAnswers(text)
            }
        }

        override suspend fun tap(target: SelectorWithState<PresentState>): ActionEvidence {
            recorded += "screen.tap($target)"
            return tapAnswers(target)
        }

        override suspend fun tap(at: ScreenPoint): ActionEvidence {
            recorded += "screen.tap($at)"
            return pointTapAnswers(at)
        }

        override suspend fun waitFor(target: SelectorWithState<State>): StateEvidence {
            recorded += "screen.waitFor($target)"
            return waitAnswers(target)
        }

        override suspend fun swipe(direction: FingerDirection): ActionEvidence {
            recorded += "screen.swipe($direction)"
            return acted("screen")
        }

        override suspend fun screenshot(): Screenshot {
            recorded += "screen.screenshot()"
            return screenshotAnswers()
        }

        override suspend fun display(): Display {
            recorded += "screen.display()"
            return displayAnswers()
        }

        override suspend fun elements(): ScreenRead {
            recorded += "screen.elements()"
            return elementsAnswers()
        }
    }

    companion object {
        private val NOT_MEASURED = Signal(false, EvidenceSource.UNAVAILABLE)
        private val NOTHING_MEASURED =
            Actionability(NOT_MEASURED, NOT_MEASURED, NOT_MEASURED, NOT_MEASURED, NOT_MEASURED)

        /** The evidence of an act that landed, with nothing measured. A test copies it to say more. */
        fun acted(target: String): ActionEvidence = ActionEvidence(
            actionId = "recorded",
            target = target,
            outcome = Outcome.Acted(FoundVia.IMMEDIATE),
            actionability = NOTHING_MEASURED,
            delivered = Signal(true, EvidenceSource.MEASURED),
            settle = null,
            injectPoint = null,
            waitedMs = 0,
        )

        /** The evidence of a wait whose state held at the first look, with nothing measured. */
        fun reached(target: String): StateEvidence = StateEvidence(
            outcome = StateOutcome.Reached(FoundVia.IMMEDIATE),
            seen = ElementEvidence(
                target = target,
                resolution = Resolution.Resolved(ResolvedChannel.TEXT),
                actionability = NOTHING_MEASURED,
                bounds = Sourced(null, EvidenceSource.UNAVAILABLE),
            ),
            waitedMs = 0,
        )
    }
}

/**
 * A device whose platform has built none of the members device-core lets one leave out. Each of those is
 * device-core's own default here, which throws `NotImplementedError`: a screenshot, the elements and the crash
 * check among them. Only the members device-core gives no default are written, and they do nothing.
 */
class UnbuiltDevice : Device {
    override val screen: Screen = object : Screen {
        override val keyboard: Keyboard = object : Keyboard {}

        override suspend fun swipe(direction: FingerDirection): ActionEvidence = RecordingDevice.acted("screen")
    }

    override suspend fun launchApp(appId: AppId, options: LaunchOptions.() -> Unit) = Unit

    override suspend fun openLink(url: String) = Unit

    override suspend fun stopApp(appId: AppId) = Unit
}
