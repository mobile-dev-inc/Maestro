package maestro.drivers

import CdpClient
import CdpTarget
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import kotlinx.coroutines.runBlocking
import maestro.Capability
import maestro.DeviceInfo
import maestro.device.DeviceOrientation
import maestro.Driver
import maestro.KeyCode
import maestro.Maestro
import maestro.MaestroException
import maestro.OnDeviceElementQuery
import maestro.Point
import maestro.ScreenRecording
import maestro.SwipeDirection
import maestro.TreeNode
import maestro.ViewHierarchy
import maestro.device.Platform
import maestro.utils.MaestroTimer
import maestro.utils.ScreenshotUtils
import maestro.web.input.inputHtmlDate
import maestro.web.input.isHtmlDateInput
import maestro.web.record.JcodecVideoEncoder
import maestro.web.record.WebScreenRecorder
import okio.Sink
import okio.buffer
import org.openqa.selenium.By
import org.openqa.selenium.InvalidArgumentException
import org.openqa.selenium.JavascriptExecutor
import org.openqa.selenium.Keys
import org.openqa.selenium.TimeoutException
import org.openqa.selenium.WebDriver
import org.openqa.selenium.WebDriverException
import org.openqa.selenium.WebElement
import org.openqa.selenium.chrome.ChromeDriver
import org.openqa.selenium.chrome.ChromeDriverService
import org.openqa.selenium.chrome.ChromeOptions
import org.openqa.selenium.chromium.ChromiumDriverLogLevel
import org.openqa.selenium.devtools.HasDevTools
import org.openqa.selenium.devtools.v158.emulation.Emulation
import org.openqa.selenium.devtools.v158.emulation.model.MediaFeature
import org.openqa.selenium.interactions.Actions
import org.openqa.selenium.interactions.PointerInput
import org.openqa.selenium.interactions.Sequence
import org.openqa.selenium.remote.RemoteWebDriver
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.*
import java.util.logging.Level
import java.util.logging.Logger


private const val SYNTHETIC_COORDINATE_SPACE_OFFSET = 100000

class CdpWebDriver(
    val isStudio: Boolean,
    private val isHeadless: Boolean = false,
    private val screenSize: String?
) : Driver {

    internal lateinit var cdpClient: CdpClient

    internal var seleniumDriver: org.openqa.selenium.WebDriver? = null
    private var maestroWebScript: String? = null
    private var lastSeenWindowHandles = setOf<String>()
    private var injectedArguments: Map<String, Any> = emptyMap()

    private var webScreenRecorder: WebScreenRecorder? = null

    init {
        Maestro::class.java.getResourceAsStream("/maestro-web.js")?.let {
            it.bufferedReader().use { br ->
                maestroWebScript = br.readText()
            }
        } ?: error("Could not read maestro web script")
    }

    override fun name(): String {
        return "Chromium Desktop Browser (Experimental)"
    }

    override fun open() {
        seleniumDriver = createSeleniumDriver()

        try {
            seleniumDriver
                ?.let { it as? HasDevTools }
                ?.devTools
                ?.createSessionIfThereIsNotOne()
        } catch (e: Exception) {
            // Swallow the exception to avoid crashing the whole process.
            // Some implementations of Selenium do not support DevTools
            // and do not fail gracefully.
        }

        if (isStudio) {
            seleniumDriver?.get("https://maestro.mobile.dev")
        }
    }

    private fun createSeleniumDriver(): WebDriver {
        System.setProperty("webdriver.chrome.silentOutput", "true")
        System.setProperty(ChromeDriverService.CHROME_DRIVER_SILENT_OUTPUT_PROPERTY, "true")
        Logger.getLogger("org.openqa.selenium").level = Level.OFF
        Logger.getLogger("org.openqa.selenium.devtools.CdpVersionFinder").level = Level.OFF

        val driverService = ChromeDriverService.Builder()
            .withLogLevel(ChromiumDriverLogLevel.OFF)
            .build()

        val driver = ChromeDriver(
            driverService,
            ChromeOptions().apply {
                addArguments("--remote-allow-origins=*")
                addArguments("--disable-search-engine-choice-screen")
                addArguments("--lang=en")

                // Disable password management
                addArguments("--password-store=basic")
                val chromePrefs = hashMapOf<String, Any>(
                    "credentials_enable_service" to false,
                    "profile.password_manager_enabled" to false,
                    "profile.password_manager_leak_detection" to false   // important one
                )
                setExperimentalOption("prefs", chromePrefs)

                setExperimentalOption("detach", true)

                if (isHeadless) {
                    addArguments("--headless=new")
                    if(screenSize != null){
                        addArguments("--window-size=" + screenSize.replace('x',','))
                    }
                    else{
                        addArguments("--window-size=1024,768")
                    }
                }
            }
        )

        val options = driver.capabilities.getCapability("goog:chromeOptions") as Map<String, Any>
        val debuggerAddress = options["debuggerAddress"] as String
        val parts = debuggerAddress.split(":")

        cdpClient = CdpClient(
            host = parts[0],
            port = parts[1].toInt()
        )

        return driver
    }

    private fun ensureOpen(): org.openqa.selenium.WebDriver {
        return seleniumDriver ?: error("Driver is not open")
    }

    /**
     * Resolves the CDP target that Chrome is actually showing the flow.
     *
     * `/json` lists a good deal more than the page under test, in no dependable order: Chrome 151
     * publishes its omnibox WebUI as `browser_ui` targets, and a profile with extensions adds
     * `background_page` and `service_worker` ones. Addressing the wrong one is quietly wrong rather
     * than loudly broken — `window.innerHeight` answers 1 instead of the viewport height, a
     * hierarchy read returns a foreign DOM, and `Page.captureScreenshot` never answers at all.
     *
     * Selenium window handles *are* CDP target ids, so the window Selenium holds is the
     * authoritative answer. The type and scheme filters only cover the case where it cannot be read.
     */
    internal fun selectTarget(targets: List<CdpTarget>, windowHandle: String?): CdpTarget? {
        return targets.firstOrNull { it.id == windowHandle }
            ?: targets.firstOrNull {
                it.type == PAGE_TARGET_TYPE && BROWSER_INTERNAL_URL_SCHEMES.none(it.url::startsWith)
            }
            ?: targets.firstOrNull { it.type == PAGE_TARGET_TYPE }
    }

    private suspend fun currentTarget(): CdpTarget {
        val targets = cdpClient.listTargets()
        val windowHandle = runCatching { seleniumDriver?.windowHandle }.getOrNull()

        return selectTarget(targets, windowHandle) ?: error(
            "No CDP page target available. Open targets: " +
                targets.joinToString { "${it.type}:${it.url}" }
        )
    }

    private fun executeJS(js: String): Any? {
        return runBlocking {
            repeat(JS_EXECUTION_MAX_ATTEMPTS) { attempt ->
                try {
                    val target = currentTarget()

                    cdpClient.evaluate("$maestroWebScript", target)

                    injectedArguments.forEach { (key, value) ->
                        cdpClient.evaluate("$key = '$value'", target)
                    }

                    val resultStr = cdpClient.evaluate(js, target)

                    // CDP returns an empty value for expressions that evaluate to undefined (e.g.
                    // window.scroll(...)). There is nothing to deserialize in that case.
                    if (resultStr.isBlank()) return@runBlocking null

                    // Convert from string to Map<String, Any> if needed
                    return@runBlocking jacksonObjectMapper().readValue(resultStr, Any::class.java)
                } catch (e: Exception) {
                    // The page can navigate or reload out from under us (e.g. right after
                    // launchApp/clearState), invalidating the CDP target mid-evaluation. Wait
                    // briefly for it to settle and retry against a freshly listed target.
                    if (isRetryableJsError(e) && attempt < JS_EXECUTION_MAX_ATTEMPTS - 1) {
                        LOGGER.warn("Transient error executing JS, retrying (attempt ${attempt + 1})", e)
                        Thread.sleep(JS_EXECUTION_RETRY_DELAY_MS)
                    } else {
                        LOGGER.error("Failed to execute JS", e)
                        return@runBlocking null
                    }
                }
            }
            return@runBlocking null
        }
    }

    private fun isRetryableJsError(e: Exception): Boolean {
        val message = e.message ?: return false
        return message.contains("getContentDescription") ||
            message.contains("navigated or closed")
    }

    private fun scrollToPoint(point: Point): Long {
        ensureOpen()
        val windowHeight = executeJS("window.innerHeight") as Int

        if (point.y >= 0 && point.y.toLong() <= windowHeight) return 0L

        val scrolledPixels =
            executeJS("(() => {const delta = ${point.y} - Math.floor(window.innerHeight / 2); window.scrollBy({ top: delta, left: 0, behavior: 'smooth' }); return delta})()") as Int
        sleep(3000L)
        return scrolledPixels.toLong()
    }

    private fun sleep(ms: Long) {
        Thread.sleep(ms)
    }

    private fun scroll(top: String, left: String) {
        executeJS("window.scroll({ top: $top, left: $left, behavior: 'smooth' })")
    }

    private fun random(start: Int, end: Int): Int {
        return Random().nextInt((end + 1) - start) + start
    }

    override fun close() {
        injectedArguments = emptyMap()

        try {
            seleniumDriver?.quit()
            webScreenRecorder?.close()
        } catch (e: Exception) {
            // Swallow the exception to avoid crashing the whole process
        }

        seleniumDriver = null
        lastSeenWindowHandles = setOf()
        webScreenRecorder = null
    }

    override fun deviceInfo(): DeviceInfo {
        val width = executeJS("window.innerWidth") as Int
        val height = executeJS("window.innerHeight") as Int

        return DeviceInfo(
            platform = Platform.WEB,
            widthPixels = width,
            heightPixels = height,
            widthGrid = width,
            heightGrid = height,
        )
    }

    override fun launchApp(
        appId: String,
        launchArguments: Map<String, Any>,
    ) {
        injectedArguments = injectedArguments + launchArguments

        val driver = ensureOpen()
        val timeouts = driver.manage().timeouts()
        val sessionPageLoadTimeout = timeouts.pageLoadTimeout

        // Same navigation as openLink, so this returns once the page has loaded.
        timeouts.pageLoadTimeout(LAUNCH_PAGE_LOAD_TIMEOUT)
        try {
            driver.get(appId)
        } catch (e: InvalidArgumentException) {
            // Not a URL (for example a mobile app id), so there is nothing to launch. This stays a
            // no-op so a flow shared with mobile can keep its app id and navigate with openLink.
            LOGGER.warn(
                "$appId is not a URL the browser can open, nothing was launched. " +
                    "A web address needs its scheme, for example https://$appId. " +
                    "(${e.firstMessageLine()})"
            )
        } catch (e: TimeoutException) {
            LOGGER.warn(
                "$appId did not finish loading within ${LAUNCH_PAGE_LOAD_TIMEOUT.seconds}s, continuing with what has loaded",
                e
            )
        } catch (e: WebDriverException) {
            // The page could not be opened (connection refused, DNS failure, ...). A MaestroException
            // makes this a failure of the flow, one that `optional` can downgrade, rather than an
            // unexpected error.
            throw MaestroException.UnableToLaunchApp("Unable to open $appId: ${e.firstMessageLine()}", e)
        } finally {
            // A failed restore must not replace the outcome of the navigation.
            try {
                timeouts.pageLoadTimeout(sessionPageLoadTimeout)
            } catch (e: Exception) {
                LOGGER.warn("Could not restore the page load timeout after launching $appId", e)
            }
        }
    }

    // Selenium appends build and session details on further lines; the first line is the error.
    private fun WebDriverException.firstMessageLine(): String? = message?.lineSequence()?.firstOrNull()

    override fun stopApp(appId: String) {
        // Not supported at the moment.
        // Simply calling driver.close() can kill the Selenium session, rendering
        // the driver inoperable.
    }

    override fun killApp(appId: String) {
        // On Web there is no Process Death like on Android so this command will be a synonym to the stop command
        stopApp(appId)
    }

    override fun contentDescriptor(excludeKeyboardElements: Boolean): TreeNode {
        ensureOpen()

        detectWindowChange()

        // retrieve view hierarchy from DOM
        // There are edge cases where executeJS returns null, and we cannot get the hierarchy. In this situation
        // we retry multiple times until throwing an error eventually. (See issue #1936)
        var contentDesc: Any? = null
        var retry = 0
        while (contentDesc == null) {
            MaestroTimer.sleep(MaestroTimer.Reason.BUFFER, PAGE_READ_DELAY_MS)
            contentDesc = executeJS("window.maestro.getContentDescription()")
            if (contentDesc == null) {
                retry++
            }
            if (retry == RETRY_FETCHING_CONTENT_DESCRIPTION) {
                throw IllegalStateException("Could not retrieve hierarchy through maestro.getContentDescription() (tried $retry times")
            }
        }

        val rawMap = contentDesc as Map<String, Any>
        val enrichedMap = injectCrossOriginIframes(rawMap)
        val root = parseDomAsTreeNodes(enrichedMap)
        seleniumDriver?.currentUrl?.let { url ->
            root.attributes["url"] = url
        }
        return root
    }

    fun parseDomAsTreeNodes(domRepresentation: Map<String, Any>): TreeNode {
        val attrs = domRepresentation["attributes"] as Map<String, Any>

        val bounds = when (val b = attrs["bounds"]) {
            is String -> b
            is Map<*, *> -> "[${b["left"]},${b["top"]}][${b["right"]},${b["bottom"]}]"
            else -> "[0,0][0,0]"
        }
        val attributes = mutableMapOf(
            "text" to attrs["text"] as String,
            "bounds" to bounds,
        )
        if (attrs.containsKey("resource-id") && attrs["resource-id"] != null) {
            attributes["resource-id"] = attrs["resource-id"] as String
        }
        if (attrs.containsKey("selected") && attrs["selected"] != null) {
            attributes["selected"] = (attrs["selected"] as Boolean).toString()
        }
        if (attrs.containsKey("synthetic") && attrs["synthetic"] != null) {
            attributes["synthetic"] = (attrs["synthetic"] as Boolean).toString()
        }
        if (attrs.containsKey("ignoreBoundsFiltering") && attrs["ignoreBoundsFiltering"] != null) {
            attributes["ignoreBoundsFiltering"] = (attrs["ignoreBoundsFiltering"] as Boolean).toString()
        }

        val children = domRepresentation["children"] as List<Map<String, Any>>

        return TreeNode(attributes = attributes, children = children.map { parseDomAsTreeNodes(it) })
    }

    private fun detectWindowChange() {
        // Checks whether there are any new window handles available and, if so, switches Selenium driver focus to it
        val driver = ensureOpen()

        if (lastSeenWindowHandles != driver.windowHandles) {
            val newHandles = driver.windowHandles - lastSeenWindowHandles
            lastSeenWindowHandles = driver.windowHandles

            if (newHandles.isNotEmpty()) {
                val newHandle = newHandles.first()
                LOGGER.info("Detected a window change, switching to new window handle $newHandle")

                driver.switchTo().window(newHandle)

                try {
                    webScreenRecorder?.onWindowChange()
                } catch (e: Exception) {
                    // Recording is best-effort and must never break hierarchy retrieval.
                    LOGGER.warn("Screen recorder failed on window change, disabling recording", e)
                    runCatching { webScreenRecorder?.close() }
                    webScreenRecorder = null
                }
            }
        }
    }

    override fun clearAppState(appId: String) {
        ensureOpen()

        val origin = try {
            val uri = URI(appId)
            if (uri.scheme.isNullOrBlank() || uri.host.isNullOrBlank()) {
                null
            } else if (uri.port == -1) {
                "${uri.scheme}://${uri.host}"
            } else {
                "${uri.scheme}://${uri.host}:${uri.port}"
            }
        } catch (e: Exception) {
            LOGGER.warn("Failed to parse origin from $appId", e)
            null
        }

        if (origin == null) {
            return
        }

        try {
            runBlocking {
                cdpClient.clearDataForOrigin(origin, "all", currentTarget())
            }
        } catch (e: Exception) {
            LOGGER.warn("Failed to clear browser data for $origin", e)
        }
    }

    override fun clearKeychain() {
        // Do nothing
    }

    override fun tap(point: Point) {
        val driver = ensureOpen()

        if (point.x >= SYNTHETIC_COORDINATE_SPACE_OFFSET && point.y >= SYNTHETIC_COORDINATE_SPACE_OFFSET) {
            tapOnSyntheticCoordinateSpace(point)
            return
        }

        val pixelsScrolled = scrollToPoint(point)

        val mouse = PointerInput(PointerInput.Kind.MOUSE, "default mouse")
        val actions = Sequence(mouse, 1)
            .addAction(
                mouse.createPointerMove(
                    Duration.ZERO,
                    PointerInput.Origin.viewport(),
                    point.x,
                    point.y - pixelsScrolled.toInt()
                )
            )

        (driver as RemoteWebDriver).perform(listOf(actions))

        Actions(driver).click().build().perform()
    }

    private fun tapOnSyntheticCoordinateSpace(point: Point) {
        val elements = contentDescriptor()

        val hit = ViewHierarchy.from(this, true)
            .getElementAt(elements, point.x, point.y)

        if (hit == null) {
            return
        }

        if (hit.attributes["synthetic"] != "true") {
            return
        }

        executeJS("window.maestro.tapOnSyntheticElement(${point.x}, ${point.y})")
    }

    override fun longPress(point: Point) {
        val driver = ensureOpen()

        val mouse = PointerInput(PointerInput.Kind.MOUSE, "default mouse")
        val actions = Sequence(mouse, 0)
            .addAction(mouse.createPointerMove(Duration.ZERO, PointerInput.Origin.viewport(), point.x, point.y))
        (driver as RemoteWebDriver).perform(listOf(actions))

        Actions(driver).clickAndHold().pause(3000L).release().build().perform()
    }

    override fun pressKey(code: KeyCode) {
        val key = mapToSeleniumKey(code)
        withActiveElement { it.sendKeys(key) }
    }

    private fun mapToSeleniumKey(code: KeyCode): Keys {
        return when (code) {
            KeyCode.ENTER -> Keys.ENTER
            KeyCode.BACKSPACE -> Keys.BACK_SPACE
            else -> error("Keycode $code is not supported on web")
        }
    }

    override fun scrollVertical() {
        // Check if this is a Flutter web app
        val isFlutter = executeJS("window.maestro.isFlutterApp()") as? Boolean ?: false
        
        if (isFlutter) {
            // Use Flutter-specific smooth animated scrolling
            executeJS("window.maestro.smoothScrollFlutter('UP', 500)")
        } else {
            // Use standard scroll for regular web pages
            scroll("window.scrollY + Math.round(window.innerHeight / 2)", "window.scrollX")
        }
    }

    override fun isKeyboardVisible(): Boolean {
        return false
    }

    override fun swipe(start: Point, end: Point, durationMs: Long) {
        val driver = ensureOpen()

        val finger = PointerInput(PointerInput.Kind.TOUCH, "finger")
        val swipe = Sequence(finger, 1)
        swipe.addAction(
            finger.createPointerMove(
                Duration.ofMillis(0),
                PointerInput.Origin.viewport(),
                start.x,
                start.y
            )
        )
        swipe.addAction(finger.createPointerDown(PointerInput.MouseButton.LEFT.asArg()))
        swipe.addAction(
            finger.createPointerMove(
                Duration.ofMillis(durationMs),
                PointerInput.Origin.viewport(),
                end.x,
                end.y
            )
        )
        swipe.addAction(finger.createPointerUp(PointerInput.MouseButton.LEFT.asArg()))
        (driver as RemoteWebDriver).perform(listOf(swipe))
    }

    override fun swipe(swipeDirection: SwipeDirection, durationMs: Long) {
        val isFlutter = executeJS("window.maestro.isFlutterApp()") as? Boolean ?: false
        
        if (isFlutter) {
            // Flutter web: Use smooth animated scrolling with easing
            executeJS("window.maestro.smoothScrollFlutter('${swipeDirection.name}', $durationMs)")
        } else {
            // HTML web: Use standard window scrolling
            when (swipeDirection) {
                SwipeDirection.UP -> scroll("window.scrollY + Math.round(window.innerHeight / 2)", "window.scrollX")
                SwipeDirection.DOWN -> scroll("window.scrollY - Math.round(window.innerHeight / 2)", "window.scrollX")
                SwipeDirection.LEFT -> scroll("window.scrollY", "window.scrollX + Math.round(window.innerWidth / 2)")
                SwipeDirection.RIGHT -> scroll("window.scrollY", "window.scrollX - Math.round(window.innerWidth / 2)")
            }
        }
    }

    override fun swipe(elementPoint: Point, direction: SwipeDirection, durationMs: Long) {
        // Ignoring elementPoint to enable a rudimentary implementation of scrollUntilVisible for web
        swipe(direction, durationMs)
    }

    override fun backPress() {
        val driver = ensureOpen()
        driver.navigate().back()
    }

    override fun inputText(text: String) {
        withActiveElement { element ->
            val jsExecutor = ensureOpen() as JavascriptExecutor
            if (element.isHtmlDateInput() && jsExecutor.inputHtmlDate(element, text)) {
                return@withActiveElement
            }

            for (c in text.toCharArray()) {
                element.sendKeys("$c")
                sleep(random(20, 100).toLong())
            }
        }
    }

    override fun openLink(link: String, appId: String?, autoVerify: Boolean, browser: Boolean) {
        val driver = ensureOpen()

        driver.get(if (link.startsWith("http")) link else "https://$link")
    }

    override fun hideKeyboard() {
        // no-op on web
        return
    }

    override fun takeScreenshot(out: Sink, compressed: Boolean) {
        runBlocking {
            val bytes = cdpClient.captureScreenshot(currentTarget())

            out.buffer().use { it.write(bytes) }
        }
    }

    override fun startScreenRecording(out: Sink): ScreenRecording {
        val driver = ensureOpen()
        val recorder = WebScreenRecorder(
            JcodecVideoEncoder(),
            driver
        )
        // Assign only after a successful start: a half-initialized recorder left
        // behind would blow up in detectWindowChange().
        val startedAt = recorder.startScreenRecording(out)
        webScreenRecorder = recorder

        return object : ScreenRecording {
            override val startedAt: Instant = startedAt

            override fun close() {
                webScreenRecorder?.let {
                    it.close()
                    it.encodeFailure?.let { failure ->
                        LOGGER.warn("Screen recording dropped ${it.failedFrames} frame(s) that failed to encode; first failure:", failure)
                    }
                }
            }
        }
    }

    override fun setLocation(latitude: Double, longitude: Double) {
        val driver = ensureOpen() as HasDevTools

        driver.devTools.createSessionIfThereIsNotOne()

        driver.devTools.send(
            Emulation.setGeolocationOverride(
                Optional.of(latitude),
                Optional.of(longitude),
                Optional.of(0.0),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty()
            )
        )
    }

    override fun setOrientation(orientation: DeviceOrientation) {
        // No op
    }

    override fun eraseText(charactersToErase: Int) {
        withActiveElement { element ->
            for (i in 0 until charactersToErase) {
                element.sendKeys(Keys.BACK_SPACE)
                sleep(random(20, 50).toLong())
            }
        }
        sleep(1000)
    }

    override fun setProxy(host: String, port: Int) {
        // Do nothing
    }

    override fun resetProxy() {
        // Do nothing
    }

    override fun isShutdown(): Boolean {
        close()
        return true
    }

    override fun waitForAppToSettle(initialHierarchy: ViewHierarchy?, appId: String?, timeoutMs: Int?): ViewHierarchy {
        return ScreenshotUtils.waitForAppToSettle(initialHierarchy, this, delayBeforeReadMs = SETTLE_READ_DELAY_MS)
    }

    override fun waitUntilScreenIsStatic(timeoutMs: Long): Boolean {
        return ScreenshotUtils.waitUntilScreenIsStatic(timeoutMs, SCREENSHOT_DIFF_THRESHOLD, this)
    }

    override fun capabilities(): List<Capability> {
        return listOf(
            Capability.FAST_HIERARCHY
        )
    }

    override fun setPermissions(appId: String, permissions: Map<String, String>) {
        // no-op for web
    }

    override fun addMedia(mediaFiles: List<File>) {
        // noop for web
    }

    override fun isAirplaneModeEnabled(): Boolean {
        return false
    }

    override fun setAirplaneMode(enabled: Boolean) {
        // Do nothing
    }

    override fun isDarkModeEnabled(): Boolean {
        return executeJS("window.matchMedia('(prefers-color-scheme: dark)').matches") as? Boolean ?: false
    }

    override fun setDarkMode(enabled: Boolean) {
        val driver = ensureOpen() as HasDevTools

        driver.devTools.createSessionIfThereIsNotOne()

        driver.devTools.send(
            Emulation.setEmulatedMedia(
                Optional.empty(),
                Optional.of(listOf(MediaFeature("prefers-color-scheme", if (enabled) "dark" else "light")))
            )
        )
    }

    override fun queryOnDeviceElements(query: OnDeviceElementQuery): List<TreeNode> {
        return when (query) {
            is OnDeviceElementQuery.Css -> queryCss(query)
            else -> super.queryOnDeviceElements(query)
        }
    }

    private fun queryCss(query: OnDeviceElementQuery.Css): List<TreeNode> {
        ensureOpen()

        // Encode the selector as a JS string literal so selectors containing quotes
        val cssArg = jacksonObjectMapper().writeValueAsString(query.css)
        MaestroTimer.sleep(MaestroTimer.Reason.BUFFER, PAGE_READ_DELAY_MS)
        val jsResult: Any? = executeJS("window.maestro.queryCss($cssArg)")

        if (jsResult == null) {
            return emptyList()
        }

        if (jsResult is List<*>) {
            return jsResult
                .mapNotNull { it as? Map<*, *> }
                .map { parseDomAsTreeNodes(it as Map<String, Any>) }
        } else {
            LOGGER.error("Unexpected result type from queryCss: ${jsResult.javaClass.name}")
            return emptyList()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun injectCrossOriginIframes(node: Map<String, Any>): Map<String, Any> {
        val attrs = node["attributes"] as Map<String, Any>
        val iframeSrc = attrs["__crossOriginIframe"] as? String

        if (iframeSrc != null) {
            val iframeContent = fetchCrossOriginIframeContent(iframeSrc)
            if (iframeContent != null) return iframeContent
            val cleanAttrs = attrs - "__crossOriginIframe"
            return mapOf("attributes" to cleanAttrs, "children" to emptyList<Any>())
        }

        val children = (node["children"] as List<Map<String, Any>>)
            .map { injectCrossOriginIframes(it) }
        return mapOf("attributes" to attrs, "children" to children)
    }

    @Suppress("UNCHECKED_CAST")
    private fun fetchCrossOriginIframeContent(iframeSrc: String): Map<String, Any>? {
        val driver = seleniumDriver ?: return null
        val jsExecutor = driver as? JavascriptExecutor ?: return null

        // Find the iframe element by its resolved src property (absolute URL)
        val iframeElement = try {
            jsExecutor.executeScript(
                "return [...document.querySelectorAll('iframe')].find(f => f.src === arguments[0]);",
                iframeSrc
            ) as? WebElement
        } catch (e: Exception) {
            LOGGER.warn("Could not find iframe element with src $iframeSrc", e)
            return null
        } ?: run {
            LOGGER.warn("No iframe element found with src $iframeSrc")
            return null
        }

        // Get the iframe's scaled viewport params (accounts for parent viewportWidth/Height scaling)
        val paramsJson = try {
            jsExecutor.executeScript(
                "return JSON.stringify(window.maestro.getIframeViewportParams(arguments[0]));",
                iframeSrc
            ) as? String
        } catch (e: Exception) {
            LOGGER.warn("Could not get viewport params for iframe $iframeSrc", e)
            return null
        } ?: return null

        val params = jacksonObjectMapper().readValue(paramsJson, Map::class.java) as Map<String, Any>
        val iframeX = (params["viewportX"]      as? Number)?.toDouble() ?: 0.0
        val iframeY = (params["viewportY"]      as? Number)?.toDouble() ?: 0.0
        val iframeW = (params["viewportWidth"]  as? Number)?.toDouble() ?: 0.0
        val iframeH = (params["viewportHeight"] as? Number)?.toDouble() ?: 0.0

        return try {
            // ChromeDriver can execute scripts inside cross-origin iframes via switchTo().frame().
            // This can race with page mutation (iframe removed/replaced between findElement and
            // switchTo), producing a StaleElementReferenceException — treat as a graceful skip.
            driver.switchTo().frame(iframeElement)
            val resultJson = jsExecutor.executeScript("""
                $maestroWebScript
                window.maestro.viewportX = $iframeX;
                window.maestro.viewportY = $iframeY;
                window.maestro.viewportWidth = $iframeW;
                window.maestro.viewportHeight = $iframeH;
                return JSON.stringify(window.maestro.getContentDescription());
            """.trimIndent()) as? String ?: return null
            jacksonObjectMapper().readValue(resultJson, Map::class.java) as? Map<String, Any>
        } catch (e: Exception) {
            LOGGER.warn("Failed to get content description from cross-origin iframe $iframeSrc", e)
            null
        } finally {
            try { driver.switchTo().defaultContent() }
            catch (e: Exception) { LOGGER.warn("Failed to switch back to default content", e) }
        }
    }

    /**
     * Locates the truly focused element, even when it lives inside a cross-origin iframe.
     *
     * When the user taps inside a cross-origin iframe the main frame's
     * `document.activeElement` is the `<iframe>` element itself.  This helper
     * detects that case, switches Selenium into the iframe, resolves the real
     * active element there, runs [action], and switches back to the default
     * content so subsequent commands target the main frame again.
     */
    private fun withActiveElement(action: (WebElement) -> Unit) {
        val driver = ensureOpen()
        val jsExecutor = driver as JavascriptExecutor

        val isIframeFocused = jsExecutor.executeScript(
            "return document.activeElement && document.activeElement.tagName.toLowerCase() === 'iframe'"
        ) as? Boolean ?: false

        if (isIframeFocused) {
            val iframe = jsExecutor.executeScript("return document.activeElement") as WebElement
            driver.switchTo().frame(iframe)
            try {
                jsExecutor.executeScript("$maestroWebScript")
                val xPath = jsExecutor.executeScript(
                    "return window.maestro.createXPathFromElement(document.activeElement)"
                ) as String
                val element = driver.findElement(By.ByXPath(xPath))
                action(element)
            } finally {
                try { driver.switchTo().defaultContent() }
                catch (e: Exception) { LOGGER.warn("Failed to switch back to default content", e) }
            }
        } else {
            // Nothing settles between launchApp and typing, and a page may focus its field just after loading.
            MaestroTimer.sleep(MaestroTimer.Reason.BUFFER, PAGE_READ_DELAY_MS)
            val xPath = executeJS("window.maestro.createXPathFromElement(document.activeElement)") as String
            val element = driver.findElement(By.ByXPath(xPath))
            action(element)
        }
    }

    companion object {
        private const val SCREENSHOT_DIFF_THRESHOLD = 0.005
        private const val RETRY_FETCHING_CONTENT_DESCRIPTION = 10
        private const val JS_EXECUTION_MAX_ATTEMPTS = 5
        private const val JS_EXECUTION_RETRY_DELAY_MS = 200L

        // Callers look for an element by reading the page over and over with no delay of their own.
        // This keeps them from flooding the browser while they wait for one to appear.
        private const val PAGE_READ_DELAY_MS = 100L

        // Added to PAGE_READ_DELAY_MS while settling. Two equal reads count as settled, so they have
        // to be far enough apart for a page to react to a tap in between.
        private const val SETTLE_READ_DELAY_MS = 200L

        private val LAUNCH_PAGE_LOAD_TIMEOUT: Duration = Duration.ofSeconds(30)

        // The only /json target type that is a real tab; everything else is a browser surface,
        // an extension worker or an iframe.
        private const val PAGE_TARGET_TYPE = "page"

        private val BROWSER_INTERNAL_URL_SCHEMES =
            listOf("chrome://", "chrome-untrusted://", "chrome-extension://", "devtools://")

        private val LOGGER = LoggerFactory.getLogger(CdpWebDriver::class.java)
    }
}

fun main() {
    val driver = CdpWebDriver(isStudio = false, isHeadless = false, screenSize = null)
    driver.open()

    try {
        driver.launchApp("https://example.com", emptyMap())
        println(driver.contentDescriptor())

        println(driver.deviceInfo())
    } finally {
        driver.close()
    }
}
