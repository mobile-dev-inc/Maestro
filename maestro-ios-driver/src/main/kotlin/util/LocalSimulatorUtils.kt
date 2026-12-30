package util

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import maestro.utils.MaestroTimer
import maestro.utils.TempFileHandler
import com.hominux.compress4j.ExtractionLimits
import com.hominux.compress4j.archivers.zip.ZipArchiveExtractor
import okio.BufferedSink
import okio.source
import org.slf4j.LoggerFactory
import util.CommandLineUtils.runCommand
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.io.path.Path

class LocalSimulatorUtils(private val tempFileHandler: TempFileHandler) {

    data class SimctlError(override val message: String, override val cause: Throwable? = null) : Throwable(message, cause)

    companion object {
        private const val DISPLAY_QUERY_TIMEOUT_SECONDS = 10L
        private const val RECORDER_STOP_TIMEOUT_SECONDS = 10L
        private const val LOG_DIR_DATE_FORMAT = "yyyy-MM-dd_HHmmss"

        internal fun recordingDisplayId(json: String): Int? {
            val displays = jacksonObjectMapper().readTree(json).path("result").path("displays")
            if (!displays.isArray) throw IOException("Missing devicectl display list")
            val integrated = displays.filter { it.path("type").has("integrated") }
            if (integrated.isEmpty()) throw IOException("Missing built-in simulator displays")
            if (integrated.size == 1) return null

            val active = integrated.singleOrNull { it.path("active").booleanValue() }
                ?: error("Cannot record screen: expected one active built-in display")
            val id = active.path("displayId")
            check(id.isIntegralNumber && id.canConvertToInt() && id.intValue() >= 0) {
                "Cannot record screen: invalid active display ID"
            }
            return id.intValue()
        }
    }

    private val homedir = System.getProperty("user.home")
    private val dateFormatter by lazy { DateTimeFormatter.ofPattern(LOG_DIR_DATE_FORMAT) }
    private val date = dateFormatter.format(LocalDateTime.now())

    private val logger = LoggerFactory.getLogger(LocalSimulatorUtils::class.java)

    private val allPermissions = listOf(
        "calendar",
        "camera",
        "contacts",
        "faceid",
        "homekit",
        "medialibrary",
        "microphone",
        "motion",
        "photos",
        "reminders",
        "siri",
        "speech",
        "userTracking",
    )

    private val simctlPermissions = listOf(
        "location"
    )

    fun list(): SimctlList {
        val command = listOf("xcrun", "simctl", "list", "-j")

        val process = ProcessBuilder(command).start()
        val json = String(process.inputStream.readBytes())

        return jacksonObjectMapper().readValue(json)
    }

    fun awaitLaunch(deviceId: String) {
        MaestroTimer.withTimeout(60000) {
            if (list()
                    .devices
                    .values
                    .flatten()
                    .find { it.udid.equals(deviceId, ignoreCase = true) }
                    ?.state == "Booted"
            ) true else null
        } ?: throw SimctlError("Device $deviceId did not boot in time")
    }

    fun awaitShutdown(deviceId: String, timeoutMs: Long = 60000) {
        MaestroTimer.withTimeout(timeoutMs) {
            if (list()
                    .devices
                    .values
                    .flatten()
                    .find { it.udid.equals(deviceId, ignoreCase = true) }
                    ?.state == "Shutdown"
            ) true else null
        } ?: throw SimctlError("Device $deviceId did not shutdown in time")
    }

    private fun xcodePath(): String {
        val process = ProcessBuilder(listOf("xcode-select", "-p"))
            .start()

        return process.inputStream.bufferedReader().readLine()
    }

    fun bootSimulator(deviceId: String) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "boot",
                deviceId
            ),
            waitForCompletion = true
        )
        awaitLaunch(deviceId)
    }

    fun shutdownSimulator(deviceId: String) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "shutdown",
                deviceId
            ),
            waitForCompletion = true
        )
        awaitShutdown(deviceId)
    }

    fun launchSimulator(
        deviceId: String,
        simulatorApp: File = File(xcodePath(), "Applications/Simulator.app"),
    ) {
        // Xcode 27 ships without Simulator.app. Callers boot via simctl first; the window is optional.
        if (!simulatorApp.exists()) {
            logger.warn("Simulator.app not found at ${simulatorApp.path}, the simulator will run without a window")
            return
        }

        var exceptionToThrow: Exception? = null

        // Up to 10 iterations => max wait time of 1 second
        repeat(10) {
            try {
                runCommand(
                    listOf(
                        "open",
                        "-a",
                        simulatorApp.path,
                        "--args",
                        "-CurrentDeviceUDID",
                        deviceId
                    )
                )
                return
            } catch (e: Exception) {
                exceptionToThrow = e
                Thread.sleep(100)
            }
        }

        exceptionToThrow?.let { throw it }
    }

    fun reboot(
        deviceId: String,
    ) {
        shutdownSimulator(deviceId)
        bootSimulator(deviceId)
    }

    fun addTrustedCertificate(
        deviceId: String,
        certificate: File,
    ) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "keychain",
                deviceId,
                "add-root-cert",
                certificate.absolutePath,
            ),
            waitForCompletion = true
        )

        reboot(deviceId)
    }

    fun terminate(deviceId: String, bundleId: String) {
        // Ignore error return: terminate will fail if the app is not running
        logger.info("[Start] Terminating app $bundleId")
        runCatching {
            runCommand(
                listOf(
                    "xcrun",
                    "simctl",
                    "terminate",
                    deviceId,
                    bundleId
                )
            )
        }.onFailure {
            if (it is InterruptedException) throw it
            if (it.message?.contains("found nothing to terminate") == false) {
                logger.info("The bundle $bundleId is already terminated")
                throw it
            }
        }
        logger.info("[Done] Terminating app $bundleId")
    }

    private fun isAppRunning(deviceId: String, bundleId: String): Boolean {
        val process = ProcessBuilder(
            listOf(
                "xcrun",
                "simctl",
                "spawn",
                deviceId,
                "launchctl",
                "list",
            )
        ).start()

        return String(process.inputStream.readBytes()).trimEnd().contains(bundleId)
    }

    private fun ensureStopped(deviceId: String, bundleId: String) {
        MaestroTimer.withTimeout(10000) {
            if (!isAppRunning(deviceId, bundleId)) true
            else {
                Thread.sleep(1000)
                null
            }
        } ?: throw SimctlError("App $bundleId did not stop in time")
    }

    private fun ensureRunning(deviceId: String, bundleId: String) {
        MaestroTimer.withTimeout(10000) {
            if (isAppRunning(deviceId, bundleId)) true
            else {
                Thread.sleep(1000)
                null
            }
        } ?: throw SimctlError("App $bundleId did not start in time")
    }

    private fun copyDirectoryRecursively(source: Path, target: Path) {
        Files.walk(source).forEach { path ->
            val targetPath = target.resolve(source.relativize(path).toString())
            if (Files.isDirectory(path)) {
                Files.createDirectories(targetPath)
            } else {
                Files.copy(path, targetPath)
            }
        }
    }

    private fun deleteFolderRecursively(folder: File): Boolean {
        if (folder.isDirectory) {
            folder.listFiles()?.forEach { child ->
                deleteFolderRecursively(child)
            }
        }
        return folder.delete()
    }

    private fun reinstallApp(deviceId: String, bundleId: String) {
        val appBinaryPath = getAppBinaryDirectory(deviceId, bundleId)
        if (appBinaryPath.isEmpty()) {
            throw SimctlError("Could not find app binary for bundle $bundleId at $appBinaryPath")
        }

        val pathToBinary = Path(appBinaryPath)
        if (Files.isDirectory(pathToBinary)) {
            val tmpDir = tempFileHandler.createTempDirectory().toPath()
            val tmpBundlePath = tmpDir.resolve("$bundleId-${System.currentTimeMillis()}.app")

            logger.info("Copying app binary from $pathToBinary to $tmpBundlePath")
            Files.copy(pathToBinary, tmpBundlePath)
            copyDirectoryRecursively(pathToBinary, tmpBundlePath)

            logger.info("Reinstalling and launching $bundleId")
            uninstall(deviceId, bundleId)
            try {
                install(deviceId, tmpBundlePath)
                refreshAssociatedDomains(deviceId, bundleId, tmpBundlePath)
            } finally {
                deleteFolderRecursively(tmpBundlePath.toFile())
            }
            logger.info("App $bundleId reinstalled and launched")
        } else {
            throw SimctlError("Could not find app binary for bundle $bundleId at $pathToBinary")
        }
    }

    fun clearAppState(deviceId: String, bundleId: String) {
        logger.info("Clearing app $bundleId state")
        // Stop the app before clearing the file system
        // This prevents the app from saving its state after it has been cleared
        terminate(deviceId, bundleId)
        ensureStopped(deviceId, bundleId)

        // reinstall the app as that is the most stable way to clear state
        reinstallApp(deviceId, bundleId)
    }

    private val associatedDomainsRefresher = AssociatedDomainsRefresher(::runtimeVersion, ::openURL, ::terminate)

    // Best effort: a failure here must not fail clearState, but cancellation still propagates.
    // See AssociatedDomainsRefresher.
    private fun refreshAssociatedDomains(deviceId: String, bundleId: String, appBundle: Path) {
        try {
            associatedDomainsRefresher.refresh(deviceId, bundleId, appBundle)
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Could not refresh associated domains for $bundleId", e)
        }
    }

    private fun runtimeVersion(deviceId: String): String? {
        val process = ProcessBuilder("xcrun", "simctl", "getenv", deviceId, "SIMULATOR_RUNTIME_VERSION")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) return null
            val version = String(process.inputStream.readBytes()).trim()
            return version.takeIf { process.exitValue() == 0 && it.isNotEmpty() }
                ?: null.also { logger.warn("Could not read the iOS runtime version of $deviceId") }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun getAppBinaryDirectory(deviceId: String, bundleId: String): String {
        val process = ProcessBuilder(
            listOf(
                "xcrun",
                "simctl",
                "get_app_container",
                deviceId,
                bundleId,
            )
        ).start()

        val output = String(process.inputStream.readBytes()).trimEnd()
        val errorOutput = String(process.errorStream.readBytes()).trimEnd()
        val exitCode = process.waitFor() //avoiding race conditions

        if (exitCode != 0) {
            throw SimctlError("Failed to get app binary directory for bundle $bundleId on device $deviceId: $errorOutput")
        }
        return output
    }

    private fun getApplicationDataDirectory(deviceId: String, bundleId: String): String {
        val process = ProcessBuilder(
            listOf(
                "xcrun",
                "simctl",
                "get_app_container",
                deviceId,
                bundleId,
                "data"
            )
        ).start()

        return String(process.inputStream.readBytes()).trimEnd()
    }

    fun launch(
        deviceId: String,
        bundleId: String,
        launchArguments: List<String> = emptyList(),
    ) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "launch",
                deviceId,
                bundleId,
            ) + launchArguments,
        )
    }

    fun launchUITestRunner(
        deviceId: String,
        port: Int,
        snapshotKeyHonorModalViews: Boolean?,
        logsDir: File,
    ) {
        val outputFile = xctestLogFile(logsDir, date)
        val params = mutableMapOf("SIMCTL_CHILD_PORT" to port.toString())
        if (snapshotKeyHonorModalViews != null) {
            params["SIMCTL_CHILD_snapshotKeyHonorModalViews"] = snapshotKeyHonorModalViews.toString()
        }
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "launch",
                "--console",
                "--terminate-running-process",
                deviceId,
                "dev.mobile.maestro-driver-iosUITests.xctrunner"
            ),
            params = params,
            outputFile = outputFile,
            waitForCompletion = false,
        )
    }

    fun setLocation(deviceId: String, latitude: Double, longitude: Double) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "location",
                deviceId,
                "set",
                "$latitude,$longitude",
            )
        )
    }

    fun openURL(deviceId: String, url: String) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "openurl",
                deviceId,
                url,
            )
        )
    }

    fun uninstall(deviceId: String, bundleId: String) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "uninstall",
                deviceId,
                bundleId
            )
        )
    }

    fun addMedia(deviceId: String, path: String) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "addmedia",
                deviceId,
                path
            )
        )
    }

    fun clearKeychain(deviceId: String) {
        runCommand(
            listOf("xcrun", "simctl", "keychain", deviceId, "reset")
        )
    }

    fun setAppleSimutilsPermissions(deviceId: String, bundleId: String, permissions: Map<String, String>) {
        val permissionsMap = permissions.toMutableMap()
        val effectivePermissionsMap = mutableMapOf<String, String>()

        if (permissionsMap.containsKey("all")) {
            val value = permissionsMap.remove("all")
            allPermissions.forEach {
                when (value) {
                    "allow" -> effectivePermissionsMap.putIfAbsent(it, allowValueForPermission(it))
                    "deny" -> effectivePermissionsMap.putIfAbsent(it, denyValueForPermission(it))
                    "unset" -> effectivePermissionsMap.putIfAbsent(it, "unset")
                    else -> throw IllegalArgumentException("Permission 'all' can be set to 'allow', 'deny' or 'unset', not '$value'")
                }
            }
        }

        // Write the explicit permissions, potentially overriding the 'all' permissions
        permissionsMap.forEach {
            if (allPermissions.contains(it.key)) {
                effectivePermissionsMap[it.key] = it.value
            }
        }

        val permissionsArgument = effectivePermissionsMap
            .filter { allPermissions.contains(it.key) }
            .map { "${it.key}=${translatePermissionValue(it.value)}" }
            .joinToString(",")

        if (permissionsArgument.isNotEmpty()) {
            try {
                logger.info("[Start] Setting permissions via pinned applesimutils")
                runCommand(
                    listOf(
                        "$homedir/.maestro/deps/applesimutils",
                        "--byId",
                        deviceId,
                        "--bundle",
                        bundleId,
                        "--setPermissions",
                        permissionsArgument
                    )
                )
                logger.info("[Done] Setting permissions pinned applesimutils")
            } catch (e: Exception) {
                logger.error("Exception while setting permissions through pinned applesimutils ${e.message}", e)
                logger.info("[Start] Setting permissions via applesimutils as fallback")
                runCommand(
                    listOf(
                        "applesimutils",
                        "--byId",
                        deviceId,
                        "--bundle",
                        bundleId,
                        "--setPermissions",
                        permissionsArgument
                    )
                )
                logger.info("[Done] Setting permissions via applesimutils as fallback")
            }
        }
    }

    fun setSimctlPermissions(deviceId: String, bundleId: String, permissions: Map<String, String>) {
        val permissionsMap = permissions.toMutableMap()
        val effectivePermissionsMap = mutableMapOf<String, String>()

        permissionsMap.remove("all")?.let { value ->
            val transformedPermissions = simctlPermissions.associateWith { permission ->
                val newValue = when (value) {
                    "allow" -> allowValueForPermission(permission)
                    "deny" -> denyValueForPermission(permission)
                    "unset" -> "unset"
                    else -> throw IllegalArgumentException("Permission 'all' can be set to 'allow', 'deny', or 'unset', not '$value'")
                }
                newValue
            }

            effectivePermissionsMap.putAll(transformedPermissions)
        }

        // Write the explicit permissions, potentially overriding the 'all' permissions
        permissionsMap.forEach {
            if (simctlPermissions.contains(it.key)) {
                effectivePermissionsMap[it.key] = it.value
            }
        }

        effectivePermissionsMap
            .forEach {
                if (simctlPermissions.contains(it.key)) {
                    when (it.key) {
                        // TODO: more simctl supported permissions can be migrated here
                        "location" -> {
                            setLocationPermission(deviceId, bundleId, it.value)
                        }
                    }
                }
            }
    }

    private fun setLocationPermission(deviceId: String, bundleId: String, value: String) {
        when (value) {
            "always" -> {
                runCommand(
                    listOf(
                        "xcrun",
                        "simctl",
                        "privacy",
                        deviceId,
                        "grant",
                        "location-always",
                        bundleId
                    )
                )
            }

            "inuse" -> {
                runCommand(
                    listOf(
                        "xcrun",
                        "simctl",
                        "privacy",
                        deviceId,
                        "grant",
                        "location",
                        bundleId
                    )
                )
            }

            "never" -> {
                runCommand(
                    listOf(
                        "xcrun",
                        "simctl",
                        "privacy",
                        deviceId,
                        "revoke",
                        "location-always",
                        bundleId
                    )
                )
            }

            "unset" -> {
                runCommand(
                    listOf(
                        "xcrun",
                        "simctl",
                        "privacy",
                        deviceId,
                        "reset",
                        "location-always",
                        bundleId
                    )
                )
            }

            else -> throw IllegalArgumentException("wrong argument value '$value' was provided for 'location' permission")
        }
    }

    private fun translatePermissionValue(value: String): String {
        return when (value) {
            "allow" -> "YES"
            "deny" -> "NO"
            else -> value
        }
    }

    private fun allowValueForPermission(permission: String): String {
        return when (permission) {
            "location" -> "always"
            else -> "YES"
        }
    }

    private fun denyValueForPermission(permission: String): String {
        return when (permission) {
            "location" -> "never"
            else -> "NO"
        }
    }

    fun install(deviceId: String, path: Path) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "install",
                deviceId,
                path.toAbsolutePath().toString(),
            )
        )
    }

    fun install(deviceId: String, stream: InputStream) {
        val extractDir = tempFileHandler.createTempDirectory()

        ZipArchiveExtractor.streaming(stream)
            .overwrite(true)
            .maxRatio(ExtractionLimits.UNLIMITED)
            .build()
            .use { it.extract(extractDir.toPath()) }

        val app = extractDir.walk()
            .filter { it.name.endsWith(".app") }
            .first()

        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "install",
                deviceId,
                app.absolutePath,
            )
        )
    }

    data class ScreenRecording(
        val process: Process,
        val file: File,
        /** When the script reported the recording live (simctl had created the output file). */
        val startedAt: Instant,
    )

    private val hasMultipleDisplays = mutableMapOf<String, Boolean>()

    private fun queryDisplays(output: File, vararg args: String): String {
        val process = ProcessBuilder("xcrun", *args)
            .redirectOutput(output)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        try {
            if (!process.waitFor(DISPLAY_QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw IOException("Could not query simulator displays with ${args.first()}")
            }
            return output.readText()
        } finally {
            if (process.isAlive) process.destroyForcibly()
            output.delete()
        }
    }

    private fun activeRecordingDisplayId(deviceId: String, output: File): Int? {
        val multiple = hasMultipleDisplays[deviceId]
        if (multiple == false) return null

        val id = try {
            val json = queryDisplays(
                output, "devicectl", "device", "info", "displays",
                "--device", deviceId, "--json-output", "-",
            )
            recordingDisplayId(json)
        } catch (e: IOException) {
            if (multiple == true) throw e
            val screens = queryDisplays(output, "simctl", "io", deviceId, "enumerate")
            val count = screens.lineSequence().count { it.trim() == "Screen Type: Integrated" }
            if (count != 1) throw IllegalStateException("Cannot identify the active built-in display", e)
            hasMultipleDisplays[deviceId] = false
            return null
        }
        check(multiple != true || id != null) { "Cannot verify the active built-in display" }
        hasMultipleDisplays[deviceId] = id != null
        return id
    }

    fun startScreenRecording(deviceId: String): ScreenRecording {
        val tempDir = tempFileHandler.createTempDirectory()
        val recording = File(tempDir, "screenrecording.mov")
        val output = File(tempDir, "displays.txt")
        val script = LocalSimulatorUtils::class.java.getResource("/screenrecord.sh")?.readText()
            ?: error("screenrecord.sh file not found")
        val builder = ProcessBuilder("bash", "-c", script).redirectErrorStream(true)
        val environment = builder.environment()
        environment["DEVICE_ID"] = deviceId
        environment["RECORDING_PATH"] = recording.path

        var displayId = activeRecordingDisplayId(deviceId, output)
        var retried = false
        while (true) {
            environment["RECORDING_DISPLAY_ID"] = displayId?.toString().orEmpty()
            val process = builder.start()
            try {
                val firstLine = process.inputStream.bufferedReader().readLine()
                val startedAt = Instant.now()
                val startFailure = if (firstLine == "RECORDING_STARTED") null else {
                    IllegalStateException(
                        "Screen recording failed to start: ${firstLine ?: "no output from recording process"}"
                    )
                }
                val current = try {
                    if (displayId == null) null else activeRecordingDisplayId(deviceId, output)
                } catch (e: Exception) {
                    if (startFailure == null || e is InterruptedException) throw e
                    startFailure.addSuppressed(e)
                    throw startFailure
                }
                if (current == displayId) {
                    if (startFailure != null) throw startFailure
                    return ScreenRecording(process, recording, startedAt)
                }
                check(!retried) { "Cannot record screen: the active built-in display kept changing" }
                retried = true
                displayId = current
            } catch (e: Throwable) {
                runCatching { stopRecorder(process) }.onFailure { e.addSuppressed(it) }
                recording.delete()
                throw e
            }
            try {
                stopRecorder(process)
            } finally {
                recording.delete()
            }
        }
    }

    fun setDeviceLanguage(deviceId: String, language: String) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "spawn",
                deviceId,
                "defaults",
                "write",
                ".GlobalPreferences.plist",
                "AppleLanguages",
                "($language)"
            )
        )
    }

    fun setDeviceLocale(deviceId: String, locale: String) {
        runCommand(
            listOf(
                "xcrun",
                "simctl",
                "spawn",
                deviceId,
                "defaults",
                "write",
                ".GlobalPreferences.plist",
                "AppleLocale",
                "-string",
                locale
            )
        )
    }

    /** Stream [deviceId]'s device log to [outputFile]; returns the Process to stop later. */
    fun startDeviceLogStream(deviceId: String, outputFile: File): Process {
        return ProcessBuilder(
            "xcrun", "simctl", "spawn", deviceId, "log", "stream", "--style", "syslog",
        ).redirectOutput(outputFile).redirectErrorStream(true).start()
    }

    private fun stopRecorder(process: Process): Int {
        try {
            process.outputStream.close()
            check(process.waitFor(RECORDER_STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                "Timed out stopping simulator screen recording"
            }
            return process.exitValue()
        } finally {
            if (process.isAlive) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
        }
    }

    @JvmOverloads
    fun stopScreenRecording(screenRecording: ScreenRecording, out: BufferedSink? = null): File {
        val exitCode = stopRecorder(screenRecording.process)
        val file = screenRecording.file
        val size = file.length()
        if (size > 0) {
            // make the media duration match the movie duration so browsers report the real length
            if (exitCode == 0) Mp4DurationNormalizer.normalize(file)
            if (out != null) file.source().use { out.writeAll(it) }
        }
        check(exitCode == 0 && size > 0) {
            "Screen recording failed: simctl exited with code $exitCode, file size $size"
        }
        return file
    }
}
