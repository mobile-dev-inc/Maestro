package maestro.engine.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import maestro.engine.device.DeviceCreateUtil
import maestro.engine.device.MissingSystemImage
import maestro.engine.util.EnvUtils
import maestro.device.Device
import maestro.device.DeviceService
import maestro.device.DeviceSpec
import maestro.device.Platform
import maestro.device.locale.AndroidLocale
import maestro.device.locale.IosLocale
import maestro.device.locale.WebLocale

/**
 * The `start_device` method: starts a device, and answers once it is up.
 *
 * `device` names one that `devices` lists as not connected. Without it, the device is one like the `options`
 * ask for, made first when there is none. They are this engine's own, and what `maestro start-device` takes:
 * - `platform`: `android`, `ios` or `web`. There is no leaving it out.
 * - `device_model` and `device_os`: which kind of device and the system on it, as `devices` names them. For
 *   Android, `device_os` may be a whole system image, such as
 *   `system-images;android-34;google_apis_playstore;arm64-v8a`.
 * - `os_version`: the system by its number alone, which `device_os` has taken the place of.
 * - `device_locale`: such as `de_DE`.
 * - `force_create`: makes the device anew when there is one like it already.
 *
 * Either way the `options` may hold `host` and `port`, where the Android devices are when not on this
 * machine, and `driver_host_port` (see [DeviceSessions]).
 *
 * It answers `device_id`, which is what other methods take as `device`.
 *
 * An Android device may take a system image that is not installed. Installing one takes minutes and may ask
 * for a licence to be accepted, so it is for a person to agree to and to watch. Nothing is started then, and
 * the answer is `missing`: the `system_image`, and `install`, the command that installs it, as its
 * arguments. Whoever asked runs that at a terminal, and asks again.
 *
 * What is said of the progress meanwhile is for a person to read, and goes to stderr.
 */
internal object StartDeviceMethod {

    fun start(params: JsonObject): JsonObject {
        val options = params.options()
        return try {
            val device = params.string("device")?.let(::listed)
                ?: DeviceCreateUtil.getOrCreateDevice(deviceSpec(options), forceCreate = options.boolean("force_create") == true)

            // The devices that are up already, so that the one that comes up is told apart from them.
            val connected = DeviceService.listConnectedDevices(host = options.string("host"), port = options.int("port"))
                .map { it.instanceId }
                .toSet()
            val started = DeviceService.startDevice(
                device = device,
                driverHostPort = options.int("driver_host_port"),
                connectedDevices = connected,
            )
            buildJsonObject { put("device_id", started.instanceId) }
        } catch (e: MissingSystemImage) {
            buildJsonObject {
                putJsonObject("missing") {
                    put("system_image", e.image)
                    putJsonArray("install") { e.install.forEach { add(it) } }
                }
            }
        } catch (e: Exception) {
            throw EngineApiError(e.message ?: e.toString())
        }
    }

    /** The device `devices` lists as [id], which is not up. */
    private fun listed(id: String): Device.AvailableForLaunch =
        DeviceService.listAvailableForLaunchDevices(includeWeb = true).firstOrNull { it.modelId == id }
            ?: throw EngineApiError("There is no device $id to start")

    /**
     * The kind of device the [options] ask for. What they leave out is as the device has it that Maestro
     * starts when asked for none in particular.
     */
    internal fun deviceSpec(options: JsonObject): DeviceSpec {
        val model = options.string("device_model")
        val os = options.string("device_os")
        val osVersion = options.string("os_version")
        val locale = options.string("device_locale")
        return when (Platform.fromString(options.string("platform") ?: throw EngineApiError("platform is required"))) {
            Platform.ANDROID -> {
                val default = DeviceSpec.Android.DEFAULT
                val wholeImage = os?.takeIf { it.startsWith("system-images;") }
                DeviceSpec.Android(
                    model = model ?: default.model,
                    // A whole image names its system in its second part.
                    os = wholeImage?.split(";")?.get(1) ?: os ?: osVersion?.let { "android-$it" } ?: default.os,
                    systemImageOverride = wholeImage,
                    locale = locale?.let { AndroidLocale.fromString(it) } ?: default.locale,
                    // An emulator runs the images of the architecture of the machine it is on.
                    cpuArchitecture = EnvUtils.getMacOSArchitecture(),
                )
            }
            Platform.IOS -> {
                val default = DeviceSpec.Ios.DEFAULT
                DeviceSpec.Ios(
                    model = model ?: default.model,
                    os = os ?: osVersion?.let { "iOS-$it" } ?: default.os,
                    locale = locale?.let { IosLocale.fromString(it) } ?: default.locale,
                )
            }
            Platform.WEB -> {
                val default = DeviceSpec.Web.DEFAULT
                DeviceSpec.Web(
                    model = model ?: default.model,
                    os = os ?: osVersion ?: default.os,
                    locale = locale?.let { WebLocale.fromString(it) } ?: default.locale,
                )
            }
        }
    }
}
