package maestro.flowexecutor.maestro2

import maestro.Maestro
import maestro.test.drivers.FakeDriver
import maestro.test.drivers.FakeLayoutElement
import maestro.test.drivers.FakeLayoutElement.Bounds
import okio.Sink
import java.util.concurrent.CountDownLatch

/** The fake devices the Maestro 2 executor's tests run against: `Maestro` over an in-process `FakeDriver`. */
object FakeDevices {

    /** The app every test flow names. It is installed on every fake device, so `launchApp` works. */
    const val APP_ID = "com.example.app"

    /** The one text on the fake device's screen. An assertion on any other text fails. */
    const val VISIBLE_TEXT = "Hello"

    /**
     * A link the fake device never finishes opening: `openLink` with it blocks until the execution is
     * cancelled. Every fake device behaves this way, so which flow waits is decided by the flow alone.
     */
    const val LINK_THAT_NEVER_OPENS = "wait://until-cancelled"

    /**
     * A text that is not on the screen at first, and is there from the first screenshot the device takes.
     * The executor takes one for a step that failed, so a command that looks for this text fails once and
     * passes when it is retried. A flow that never looks for it, or never fails, does not notice.
     */
    const val TEXT_THAT_APPEARS_LATER = "Here at the second attempt"

    /** A device showing [VISIBLE_TEXT], with [APP_ID] installed. */
    fun device(driver: FakeDriver = WaitingFakeDriver()): Maestro {
        driver.setLayout(screen())
        driver.addInstalledApp(APP_ID)
        driver.open()
        return Maestro(driver)
    }

    private fun screen(vararg moreTexts: String) = FakeLayoutElement().apply {
        element {
            text = VISIBLE_TEXT
            bounds = Bounds(0, 0, 100, 100)
        }
        moreTexts.forEach { more ->
            element {
                text = more
                bounds = Bounds(0, 100, 100, 200)
            }
        }
    }

    /**
     * A `FakeDriver` that blocks in `openLink` for [LINK_THAT_NEVER_OPENS]. `Maestro` makes driver calls
     * interruptible, so cancelling the execution interrupts the wait. Nothing else blocks: the screenshot
     * and the hierarchy a failed step captures still work.
     *
     * It also puts [TEXT_THAT_APPEARS_LATER] on the screen once it has taken a screenshot.
     */
    open class WaitingFakeDriver : FakeDriver() {
        override fun openLink(link: String, appId: String?, autoVerify: Boolean, browser: Boolean) {
            if (link == LINK_THAT_NEVER_OPENS) CountDownLatch(1).await()
            super.openLink(link, appId, autoVerify, browser)
        }

        override fun takeScreenshot(out: Sink, compressed: Boolean) {
            super.takeScreenshot(out, compressed)
            setLayout(screen(TEXT_THAT_APPEARS_LATER))
        }
    }
}
