package maestro.drivers

import CdpClient
import CdpTarget
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import maestro.KeyCode
import maestro.OnDeviceElementQuery
import maestro.Point
import maestro.utils.MaestroTimer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.openqa.selenium.interactions.Sequence
import org.openqa.selenium.remote.RemoteWebDriver
import kotlin.system.measureTimeMillis

/** Where the web driver waits, and where it must not. */
class CdpWebDriverWaitsTest {

    private val gestures = mutableListOf<Sequence>()

    // How long the driver paused ahead of each read of the page, in order.
    private val pausesBeforeReads = mutableListOf<Long>()
    private var pausedMs = 0L

    @BeforeEach
    fun recordPauses() {
        MaestroTimer.setTimerFunc { _, ms -> pausedMs += ms }
    }

    @AfterEach
    fun restoreTimer() {
        MaestroTimer.setTimerFunc { _, ms -> Thread.sleep(ms) }
    }

    private fun driverShowing(hierarchyJson: String): CdpWebDriver {
        val page = CdpTarget(id = "page", title = "page", url = "https://example.com/", type = "page")
        val cdp = mockk<CdpClient>()
        coEvery { cdp.listTargets() } returns listOf(page)
        coEvery { cdp.evaluate(any(), any()) } answers {
            val js = firstArg<String>()
            when {
                js == "window.maestro.getContentDescription()" -> hierarchyJson.also { recordRead() }
                js.startsWith("window.maestro.queryCss(") -> "[]".also { recordRead() }
                js == "window.maestro.createXPathFromElement(document.activeElement)" ->
                    "\"/html/body/input\"".also { recordRead() }
                js == "window.innerWidth" || js == "window.innerHeight" -> "1000"
                else -> ""
            }
        }

        val selenium = mockk<RemoteWebDriver>(relaxed = true)
        every { selenium.windowHandle } returns "page"
        every { selenium.windowHandles } returns setOf("page")
        every { selenium.currentUrl } returns "https://example.com/"
        every { selenium.perform(any()) } answers { gestures += firstArg<Collection<Sequence>>() }

        return CdpWebDriver(isStudio = false, isHeadless = true, screenSize = null).apply {
            seleniumDriver = selenium
            cdpClient = cdp
        }
    }

    private fun recordRead() {
        pausesBeforeReads += pausedMs
        pausedMs = 0
    }

    @Test
    fun `tap moves the pointer to the element at once`() {
        driverShowing(PAGE).tap(Point(100, 200))

        val moves = gestures
            .flatMap { it.encode()["actions"] as List<*> }
            .map { it as Map<*, *> }
            .filter { it["type"] == "pointerMove" }

        assertThat(moves.map { it["duration"] }).containsExactly(0L)
    }

    @Test
    fun `reading the size of the page does not wait`() {
        val driver = driverShowing(PAGE)

        // The fastest of a few runs, so a slow machine cannot fail this.
        val fastest = (1..5).minOf { measureTimeMillis { driver.deviceInfo() } }

        assertThat(fastest).isLessThan(100L)
    }

    @Test
    fun `settling leaves the page time to change before each read`() {
        driverShowing(PAGE).waitForAppToSettle(initialHierarchy = null, appId = null, timeoutMs = null)

        assertThat(pausesBeforeReads).containsExactly(300L, 300L)
    }

    @Test
    fun `a page with no hierarchy yet is retried for a second`() {
        val driver = driverShowing("null")

        assertThrows<IllegalStateException> { driver.contentDescriptor(excludeKeyboardElements = false) }

        assertThat(pausesBeforeReads).isEqualTo(List(10) { 100L })
    }

    @Test
    fun `css queries, which callers repeat without a delay, are spaced out`() {
        val driver = driverShowing(PAGE)

        repeat(2) { driver.queryOnDeviceElements(OnDeviceElementQuery.Css("button")) }

        assertThat(pausesBeforeReads).containsExactly(100L, 100L)
    }

    @Test
    fun `typing gives the page time to focus a field first`() {
        driverShowing(PAGE).pressKey(KeyCode.ENTER)

        assertThat(pausesBeforeReads).containsExactly(100L)
    }

    private companion object {
        const val PAGE = """{"attributes":{"text":"","bounds":"[0,0][1000,1000]"},"children":[]}"""
    }
}
