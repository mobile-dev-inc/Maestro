package maestro.drivers

import com.google.common.truth.Truth.assertThat
import maestro.drivers.AndroidAccessibilityServiceSwitch.Companion.SERVICE
import org.junit.jupiter.api.Test

/**
 * [AndroidAccessibilityServiceSwitch] against a fake `settings` command: it should enable only
 * Maestro's service during a run and put back exactly what the device had before.
 */
class AndroidAccessibilityServiceSwitchTest {

    /** A tiny stand-in for `adb shell settings ... secure ...`, backed by a map. */
    private class FakeSettings(vararg initial: Pair<String, String>) {
        val values = mutableMapOf(*initial)
        val commands = mutableListOf<String>()

        fun shell(command: String): String {
            commands += command
            val parts = command.split(" ", limit = 5)
            check(parts[0] == "settings" && parts[2] == "secure") { "unexpected command: $command" }
            return when (parts[1]) {
                "get" -> values[parts[3]] ?: "null"
                "put" -> { values[parts[3]] = parts[4].removeSurrounding("'"); "" }
                "delete" -> { values.remove(parts[3]); "" }
                else -> error("unexpected command: $command")
            }
        }
    }

    @Test
    fun `enables only Maestro's service and restores the user's services afterwards`() {
        val talkBack = "com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService"
        val settings = FakeSettings(
            "enabled_accessibility_services" to talkBack,
            "accessibility_enabled" to "1",
        )
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        switch.enable()
        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(SERVICE)
        assertThat(settings.values["accessibility_enabled"]).isEqualTo("1")

        switch.restore()
        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(talkBack)
        assertThat(settings.values["accessibility_enabled"]).isEqualTo("1")
    }

    @Test
    fun `deletes settings that did not exist before the run`() {
        val settings = FakeSettings()
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        switch.enable()
        switch.restore()

        assertThat(settings.values).isEmpty()
    }

    @Test
    fun `a service left behind by an earlier run is not restored as the user's`() {
        val other = "com.example/.SomeService"
        val settings = FakeSettings(
            "enabled_accessibility_services" to "$SERVICE:$other",
            "accessibility_enabled" to "1",
        )
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        switch.enable()
        switch.restore()

        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(other)
    }

    @Test
    fun `restore without enable touches nothing`() {
        val settings = FakeSettings("accessibility_enabled" to "0")

        AndroidAccessibilityServiceSwitch(settings::shell).restore()

        assertThat(settings.commands).isEmpty()
    }

    @Test
    fun `a failure to enable is not fatal and leaves nothing to restore`() {
        val switch = AndroidAccessibilityServiceSwitch { error("adb went away") }

        switch.enable()
        switch.restore()
    }

    @Test
    fun `a failure part-way through enabling still restores the user's services`() {
        val talkBack = "com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService"
        val settings = FakeSettings(
            "enabled_accessibility_services" to talkBack,
            "accessibility_enabled" to "1",
        )
        // The first write lands, then adb drops before the second.
        val switch = AndroidAccessibilityServiceSwitch { command ->
            if (command.startsWith("settings put secure accessibility_enabled")) error("adb went away")
            settings.shell(command)
        }

        switch.enable()
        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(SERVICE)

        switch.restore()
        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(talkBack)
    }

    @Test
    fun `withoutMaestro strips both forms of the component name`() {
        assertThat(AndroidAccessibilityServiceSwitch.withoutMaestro("dev.mobile.maestro/.accessibility.MaestroAccessibilityService"))
            .isNull()
        assertThat(AndroidAccessibilityServiceSwitch.withoutMaestro("a/.A:$SERVICE:b/.B")).isEqualTo("a/.A:b/.B")
        assertThat(AndroidAccessibilityServiceSwitch.withoutMaestro(null)).isNull()
    }
}
