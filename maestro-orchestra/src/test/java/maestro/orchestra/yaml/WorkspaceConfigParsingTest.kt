package maestro.orchestra.yaml

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Paths

class WorkspaceConfigParsingTest {

    private fun disableAnimations(platform: String, yaml: String): Boolean? {
        val config = MaestroFlowParser.parseWorkspaceConfig(Paths.get("config.yaml"), yaml.trimIndent()).platform
        return if (platform == "android") config?.android?.disableAnimations else config?.ios?.disableAnimations
    }

    @ParameterizedTest
    @ValueSource(strings = ["android", "ios"])
    fun `disableAnimations is null when the platform block leaves it unset`(platform: String) {
        assertThat(
            disableAnimations(
                platform,
                """
                platform:
                  $platform: {}
                """
            )
        ).isNull()
    }

    @ParameterizedTest
    @ValueSource(strings = ["android", "ios"])
    fun `disableAnimations is null when the config has no platform block`(platform: String) {
        assertThat(disableAnimations(platform, "flows:\n  - \"*\"")).isNull()
    }

    @ParameterizedTest
    @ValueSource(strings = ["android", "ios"])
    fun `disableAnimations keeps an explicit false`(platform: String) {
        assertThat(
            disableAnimations(
                platform,
                """
                platform:
                  $platform:
                    disableAnimations: false
                """
            )
        ).isFalse()
    }
}
