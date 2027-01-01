package maestro.flowexecutor.maestro3.commands

import dev.mobile.devicecore.prototype.api.Absent
import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.PresentState
import dev.mobile.devicecore.prototype.api.ScreenPoint
import dev.mobile.devicecore.prototype.api.SelectorWithState

/**
 * One thing to do on the device, with every value evaluated. A step is a plain value with no id, timing or
 * outcome, and two steps with the same values are equal.
 *
 * Every member's name ends in `Step`. The device adapter's import rule knows a step by that.
 */
internal sealed interface DeviceStep

/** One tap on an element. */
internal data class TapOnStep(val element: SelectorWithState<PresentState>) : DeviceStep

/** One tap at a place on the screen. */
internal data class TapAtPointStep(val point: ScreenPoint) : DeviceStep

/** The element has to be on screen. */
internal data class AssertVisibleStep(val element: SelectorWithState<PresentState>) : DeviceStep

/** The element has to be off screen. Only a `notVisible` condition makes one. */
internal data class AssertNotVisibleStep(val element: SelectorWithState<Absent>) : DeviceStep

/** Type [text] into the focused field. */
internal data class InputTextStep(val text: String) : DeviceStep

/** Start the app. */
internal data class LaunchAppStep(val appId: AppId) : DeviceStep

/**
 * Take a screenshot.
 *
 * @property fileName the name the flow gives it, without an extension.
 */
internal data class TakeScreenshotStep(val fileName: String) : DeviceStep
