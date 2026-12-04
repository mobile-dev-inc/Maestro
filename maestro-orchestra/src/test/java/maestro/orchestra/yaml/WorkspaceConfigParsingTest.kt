package maestro.orchestra.yaml

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Paths

class WorkspaceConfigParsingTest {

    private fun iosDisableAnimations(yaml: String): Boolean? =
        MaestroFlowParser.parseWorkspaceConfig(Paths.get("config.yaml"), yaml.trimIndent())
            .platform?.ios?.disableAnimations

    @Test
    fun `iOS disableAnimations is null when the ios block leaves it unset`() {
        assertThat(
            iosDisableAnimations(
                """
                platform:
                  ios:
                    snapshotKeyHonorModalViews: false
                """
            )
        ).isNull()
    }

    @Test
    fun `iOS disableAnimations is null when the config has no platform block`() {
        assertThat(iosDisableAnimations("flows:\n  - \"*\"")).isNull()
    }

    @Test
    fun `iOS disableAnimations keeps an explicit false`() {
        assertThat(
            iosDisableAnimations(
                """
                platform:
                  ios:
                    disableAnimations: false
                """
            )
        ).isFalse()
    }
}
