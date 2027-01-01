package maestro.flowexecutor.maestro3.interpreter

import dev.mobile.devicecore.prototype.api.AppId
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import java.time.Instant

/** The device, as the interpreter uses it. The device adapter implements it. */
interface StepDevice {
    /** The device's platform, or null when whoever connected the device did not say. */
    val platform: DevicePlatform?

    /** Does one step on the device. A failure is part of what comes back and is never thrown. */
    suspend fun perform(step: DeviceStep): Performed

    /** Takes what is on screen now. It never throws: a part that could not be taken is null. */
    suspend fun captureScreen(): ScreenCapture

    /**
     * An `AppCrashed` when the app has crashed, or null. A check that could not be made, such as on a device
     * that is gone, gives null too: it gives no other failure and does not throw for that.
     */
    suspend fun crash(appId: AppId): AppCrashed?

    /** Stops what the flow left open, such as a recording. */
    suspend fun stopOpen()
}

/**
 * What came of one step. It holds bytes, so it is a plain class and two are never equal: compare its parts.
 *
 * @property evidence what the step found on the screen, when it looked for an element.
 * @property screenshot the PNG a screenshot step took. The interpreter chooses the artifact it becomes.
 */
class Performed(val outcome: StepOutcome, val evidence: StepEvidence? = null, val screenshot: ByteArray? = null)

/**
 * What was on screen at one moment.
 *
 * @property screenshotPng null when the screenshot could not be taken.
 * @property hierarchyJson null when the hierarchy could not be read.
 */
class ScreenCapture(val screenshotPng: ByteArray?, val hierarchyJson: String?)

/** The time. Everything that stamps an event reads it from here. */
fun interface Clock {
    /** The time now. */
    fun now(): Instant
}

/** Where a file the execution produces goes. The artifact writer implements it. */
interface ArtifactSink {
    /**
     * Puts one file in the bundle.
     *
     * @param stepId the step the file belongs to, or null when it belongs to the whole flow.
     * @param name the file's name without an extension, as a flow may give it.
     */
    suspend fun write(stepId: Int?, kind: ArtifactKind, format: ArtifactFormat, name: String, bytes: ByteArray): ArtifactWrite

    /** Does what was registered to go before the manifest, writes `manifest.json` and returns what it wrote. */
    suspend fun finish(): ArtifactManifest
}

/** What came of writing one file. */
sealed interface ArtifactWrite {
    /**
     * The file is in the bundle.
     *
     * @property relativePath its path from the bundle's root.
     */
    data class Written(val relativePath: String) : ArtifactWrite

    /**
     * The file was not written.
     *
     * @property reason why, in words.
     */
    data class Rejected(val reason: String) : ArtifactWrite
}
