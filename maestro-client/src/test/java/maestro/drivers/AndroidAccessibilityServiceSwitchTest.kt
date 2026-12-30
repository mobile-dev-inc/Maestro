package maestro.drivers

import com.google.common.truth.Truth.assertThat
import maestro.drivers.AndroidAccessibilityServiceSwitch.Companion.SERVICE
import org.junit.jupiter.api.Test

/**
 * [AndroidAccessibilityServiceSwitch] against a fake `settings` command: it should enable only
 * Maestro's service, only once Chrome is on screen, and put back exactly what the device had
 * before.
 */
class AndroidAccessibilityServiceSwitchTest {

    /**
     * A tiny stand-in for `adb shell settings ... secure ...`, backed by a map, and for the
     * `dumpsys` that says which activity is resumed.
     */
    private class FakeSettings(vararg initial: Pair<String, String>) {
        val values = mutableMapOf(*initial)
        val commands = mutableListOf<String>()
        var resumed = resumedLine("com.android.chrome/com.google.android.apps.chrome.Main")

        fun shell(command: String): String {
            if (command.startsWith("dumpsys activity")) return resumed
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
        val settings = FakeSettings(
            "enabled_accessibility_services" to TALKBACK,
            "accessibility_enabled" to "1",
        )
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        assertThat(switch.enableIfShowsChrome(CHROME_SCREEN)).isTrue()
        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(SERVICE)
        assertThat(settings.values["accessibility_enabled"]).isEqualTo("1")

        switch.restore()
        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(TALKBACK)
        assertThat(settings.values["accessibility_enabled"]).isEqualTo("1")
    }

    @Test
    fun `does nothing while Chrome is not on screen`() {
        val settings = FakeSettings()
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        assertThat(switch.enableIfShowsChrome(OTHER_APP_SCREEN)).isFalse()
        switch.restore()

        assertThat(settings.commands).isEmpty()
    }

    @Test
    fun `does nothing while Chrome's window lingers behind an app just launched over it`() {
        val settings = FakeSettings().apply { resumed = resumedLine("com.example.bank/.MainActivity") }
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        assertThat(switch.enableIfShowsChrome(CHROME_SCREEN)).isFalse()
        assertThat(settings.commands).isEmpty()

        settings.resumed = resumedLine("com.android.chrome/com.google.android.apps.chrome.Main")
        assertThat(switch.enableIfShowsChrome(CHROME_SCREEN)).isTrue()
    }

    @Test
    fun `goes by the hierarchy when the resumed activity cannot be read`() {
        val settings = FakeSettings().apply { resumed = "" }
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        assertThat(switch.enableIfShowsChrome(CHROME_SCREEN)).isTrue()
    }

    @Test
    fun `recognises Chrome's beta, dev and canary channels`() {
        for (chrome in listOf("com.chrome.beta", "com.chrome.dev", "com.chrome.canary")) {
            val settings = FakeSettings().apply { resumed = resumedLine("$chrome/com.google.android.apps.chrome.Main") }
            val switch = AndroidAccessibilityServiceSwitch(settings::shell)

            assertThat(switch.enableIfShowsChrome("""<node package="$chrome" />""")).isTrue()
        }
    }

    @Test
    fun `enables once however often Chrome is seen`() {
        val settings = FakeSettings()
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        assertThat(switch.enableIfShowsChrome(CHROME_SCREEN)).isTrue()
        val commandsAfterFirst = settings.commands.toList()
        assertThat(switch.enableIfShowsChrome(CHROME_SCREEN)).isFalse()

        assertThat(settings.commands).isEqualTo(commandsAfterFirst)
    }

    @Test
    fun `deletes settings that did not exist before the run`() {
        val settings = FakeSettings()
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        switch.enableIfShowsChrome(CHROME_SCREEN)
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

        switch.enableIfShowsChrome(CHROME_SCREEN)
        switch.restore()

        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(other)
    }

    @Test
    fun `clears a service left behind by an earlier run before enabling it, so Android binds it again`() {
        val settings = FakeSettings("enabled_accessibility_services" to SERVICE)
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        switch.enableIfShowsChrome(CHROME_SCREEN)

        assertThat(settings.commands).containsAtLeast(
            "settings delete secure enabled_accessibility_services",
            "settings put secure enabled_accessibility_services $SERVICE",
        ).inOrder()
    }

    @Test
    fun `does not clear the setting when Maestro's service is not in it`() {
        val settings = FakeSettings("enabled_accessibility_services" to TALKBACK)
        val switch = AndroidAccessibilityServiceSwitch(settings::shell)

        switch.enableIfShowsChrome(CHROME_SCREEN)

        assertThat(settings.commands).doesNotContain("settings delete secure enabled_accessibility_services")
    }

    @Test
    fun `showsWebContent spots a web page's tree`() {
        assertThat(AndroidAccessibilityServiceSwitch.showsWebContent(CHROME_SCREEN)).isFalse()
        assertThat(
            AndroidAccessibilityServiceSwitch.showsWebContent(
                """<node class="android.webkit.WebView" package="com.android.chrome" />"""
            )
        ).isTrue()
    }

    @Test
    fun `a failure to enable is not fatal and is not retried`() {
        var calls = 0
        val switch = AndroidAccessibilityServiceSwitch { calls++; error("adb went away") }

        switch.enableIfShowsChrome(CHROME_SCREEN)
        val callsAfterFirst = calls
        switch.enableIfShowsChrome(CHROME_SCREEN)
        switch.restore()

        assertThat(calls).isEqualTo(callsAfterFirst)
    }

    @Test
    fun `a failure part-way through enabling still restores the user's services`() {
        val settings = FakeSettings(
            "enabled_accessibility_services" to TALKBACK,
            "accessibility_enabled" to "1",
        )
        // The first write lands, then adb drops before the second.
        val switch = AndroidAccessibilityServiceSwitch { command ->
            if (command.startsWith("settings put secure accessibility_enabled")) error("adb went away")
            settings.shell(command)
        }

        switch.enableIfShowsChrome(CHROME_SCREEN)
        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(SERVICE)

        switch.restore()
        assertThat(settings.values["enabled_accessibility_services"]).isEqualTo(TALKBACK)
    }

    @Test
    fun `withoutMaestro strips both forms of the component name`() {
        assertThat(AndroidAccessibilityServiceSwitch.withoutMaestro("dev.mobile.maestro/.accessibility.MaestroAccessibilityService"))
            .isNull()
        assertThat(AndroidAccessibilityServiceSwitch.withoutMaestro("a/.A:$SERVICE:b/.B")).isEqualTo("a/.A:b/.B")
        assertThat(AndroidAccessibilityServiceSwitch.withoutMaestro(null)).isNull()
    }

    private companion object {
        fun resumedLine(component: String) = "    topResumedActivity=ActivityRecord{1 u0 $component t1}"

        const val TALKBACK = "com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService"

        val CHROME_SCREEN = """
            <hierarchy rotation="0">
              <node package="com.android.systemui" />
              <node package="com.android.chrome" text="example.com" />
            </hierarchy>
        """.trimIndent()

        val OTHER_APP_SCREEN = """
            <hierarchy rotation="0">
              <node package="com.android.systemui" />
              <node package="com.example.bank" text="Log in" />
            </hierarchy>
        """.trimIndent()
    }
}
