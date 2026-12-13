package maestro.cli.engineapi

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import maestro.Maestro
import maestro.cli.CliError
import maestro.cli.session.MaestroSessionManager
import maestro.cli.util.isPortAvailable
import maestro.orchestra.WorkspaceConfig.PlatformConfiguration
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The devices this process is connected to. A device is connected to by the first request that names it, and
 * stays connected until the process ends.
 *
 * How a device is connected to is in the `options` of the request that names it first. They are this engine's
 * own, and are what the `test` command takes:
 *
 * - `reinstall_driver`: whether Maestro's driver is installed afresh. It is, unless this is `false`.
 * - `driver_host_port`: the port on this machine the driver is reached at. One that is free is taken otherwise.
 * - `headless` and `screen_size`: how a browser is opened.
 * - `apple_team_id`: who signs the driver of an iOS device.
 * - `host` and `port`: where the Android devices are, when not on this machine.
 * - `platform`: the platform the user asked for, which decides what a device that is not found is taken for.
 * - `ios_snapshot_key_honor_modal_views`: what a workspace's configuration asks of the iOS driver. `plan`
 *   answers it among its `options`, to be handed back.
 */
internal class DeviceSessions(
    /** Connects to a device. A test puts a device of its own here. */
    private val connect: (deviceId: String, options: JsonObject) -> Session = ::connectTo,
) : AutoCloseable {
    private val sessions = ConcurrentHashMap<String, Session>()

    /** Is told of each device, once it has been connected to. */
    @Volatile
    var onConnected: (Session) -> Unit = {}

    fun <T> withSession(
        deviceId: String,
        options: JsonObject = JsonObject(emptyMap()),
        block: (Session) -> T,
    ): T {
        val session = sessions.computeIfAbsent(deviceId) {
            connect(deviceId, options).also { onConnected(it) }
        }
        return block(session)
    }

    override fun close() {
        sessions.values.forEach { session ->
            runCatching { session.close() }
        }
        sessions.clear()
    }

    /** A device this process is connected to. [platform] and [type] are as `devices` gives them. */
    class Session(
        val maestro: Maestro,
        val platform: String,
        val type: String,
        val deviceId: String,
        private val actions: Actions,
        private val onClose: () -> Unit = { maestro.close() },
    ) {
        /** Has [receive] told of each tap, swipe and text sent to the device while [block] runs. */
        fun <T> reportingActions(receive: (JsonObject) -> Unit, block: () -> T): T {
            actions.listeners += receive
            try {
                return block()
            } finally {
                actions.listeners -= receive
            }
        }

        fun close() = onClose()
    }

    /** Where a device's driver reports what it does to the screen. Someone listens only while a flow runs. */
    class Actions {
        val listeners = CopyOnWriteArrayList<(JsonObject) -> Unit>()

        fun report(action: JsonObject) {
            listeners.forEach { it(action) }
        }
    }

    private companion object {

        fun connectTo(deviceId: String, options: JsonObject): Session {
            val actions = Actions()
            val opened = MaestroSessionManager.openSession(
                host = options.string("host"),
                port = options.int("port"),
                driverHostPort = driverHostPort(options.int("driver_host_port")),
                deviceId = deviceId,
                teamId = options.string("apple_team_id"),
                platform = options.string("platform"),
                isHeadless = options.boolean("headless") ?: false,
                screenSize = options.string("screen_size"),
                reinstallDriver = options.boolean("reinstall_driver") ?: true,
                platformConfiguration = options.boolean("ios_snapshot_key_honor_modal_views")?.let {
                    PlatformConfiguration(ios = PlatformConfiguration.IOSConfiguration(snapshotKeyHonorModalViews = it))
                },
                wrapDriver = { driver, platform -> ActionReportingDriver(driver, platform.name.lowercase(), actions::report) },
            )
            return Session(
                maestro = opened.session.maestro,
                platform = opened.platform.name.lowercase(),
                type = opened.deviceType.name.lowercase(),
                deviceId = deviceId,
                actions = actions,
                // It is closed as this process ends, unless another Maestro is still using the device.
                onClose = {},
            )
        }

        /** The port that was asked for, which has to be free, or one that is. */
        private fun driverHostPort(asked: Int?): Int {
            if (asked == null) return ServerSocket(0).use { it.localPort }
            if (!isPortAvailable(asked)) throw CliError("Requested driver host port $asked is not available")
            return asked
        }

        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

        private fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    }
}
