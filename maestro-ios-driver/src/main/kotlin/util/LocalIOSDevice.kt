package util

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.io.File
import java.util.concurrent.TimeUnit

class DeviceCtlProcess {

    fun devicectlDevicesOutput(): File {
        val tempOutput = File.createTempFile("devicectl_response", ".json")
        ProcessBuilder(listOf("xcrun", "devicectl", "--json-output", tempOutput.path, "list", "devices"))
            .redirectError(ProcessBuilder.Redirect.PIPE).start().apply {
                waitFor()
            }

        return tempOutput
    }

    fun connectDevice(deviceId: String) {
        val process = ProcessBuilder(
            listOf("xcrun", "devicectl", "device", "info", "details", "--device", deviceId)
        )
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.PIPE)
            .start()
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly()
        }
    }
}

class LocalIOSDevice(private val deviceCtlProcess: DeviceCtlProcess = DeviceCtlProcess()) {

    fun uninstall(deviceId: String, bundleIdentifier: String) {
        CommandLineUtils.runCommand(
            listOf(
                "xcrun",
                "devicectl",
                "device",
                "uninstall",
                "app",
                "--device",
                deviceId,
                bundleIdentifier
            )
        )
    }

    fun connectDevice(deviceId: String) {
        deviceCtlProcess.connectDevice(deviceId)
    }

    fun ensureConnected(deviceId: String): DeviceCtlResponse.Device {
        var device = listDeviceViaDeviceCtl(deviceId)
        if (device.platform != ApplePlatform.TVOS || device.connectionProperties.tunnelIPAddress != null) {
            return device
        }
        connectDevice(device.identifier)
        repeat(3) { attempt ->
            device = listDeviceViaDeviceCtl(deviceId)
            if (device.connectionProperties.tunnelIPAddress != null) {
                return device
            }
            if (attempt < 2) {
                Thread.sleep(500)
            }
        }
        return device
    }

    fun listDeviceViaDeviceCtl(deviceId: String): DeviceCtlResponse.Device {
        return listDeviceViaDeviceCtl().find {
            it.hardwareProperties?.udid == deviceId
        } ?: throw IllegalArgumentException("iOS device with identifier $deviceId not connected or available")
    }

    fun listDeviceViaDeviceCtl(): List<DeviceCtlResponse.Device> {
        val tempOutput = deviceCtlProcess.devicectlDevicesOutput()
        try {
            val bytes = tempOutput.readBytes()
            val response = String(bytes)
            if (response.isBlank()) return emptyList()

            val mapper = jacksonObjectMapper()
            mapper.configure(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, false)
            val deviceCtlResponse = mapper.readValue<DeviceCtlResponse>(response)
            return deviceCtlResponse.result.devices
        } finally {
            tempOutput.delete()
        }
    }
}