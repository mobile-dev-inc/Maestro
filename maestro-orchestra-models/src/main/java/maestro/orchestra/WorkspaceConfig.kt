package maestro.orchestra

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonCreator
import kotlin.reflect.full.declaredMemberProperties

data class WorkspaceConfig(
    val flows: StringList? = null,
    val includeTags: StringList? = null,
    val excludeTags: StringList? = null,
    val executionOrder: ExecutionOrder? = null,
    val baselineBranch: String? = null,
    val notifications: MaestroNotificationConfiguration? = null,
    @Deprecated("not supported now by default on cloud") val disableRetries: Boolean = false,
    val platform: PlatformConfiguration? = PlatformConfiguration(
        android = PlatformConfiguration.AndroidConfiguration(),
        ios = PlatformConfiguration.IOSConfiguration()
    ),
    val testOutputDir: String? = null,
    /**
     * Which version of Maestro the workspace's flows are written for. The `maestro` CLI reads it to pick the
     * engine that runs them. Nothing here acts on it: it is listed so that it counts as a known key.
     */
    val version: String? = null,
) {

    data class MaestroNotificationConfiguration(
        val email: EmailConfig? = null,
        val slack: SlackConfig? = null,
    ) {
        data class EmailConfig(
            val recipients: List<String>,
            val enabled: Boolean = true,
            val onSuccess: Boolean = false,
        )

        data class SlackConfig(
            val channels: List<String>,
            val apiKey: String,
            val enabled: Boolean = true,
            val onSuccess: Boolean = false,
        )
    }

    data class PlatformConfiguration(
        val android: AndroidConfiguration? = null,
        val ios: IOSConfiguration? = null
    ) {
        // disableAnimations is null when the workspace doesn't set it, so the runner can pick its own default.
        data class AndroidConfiguration(
            val disableAnimations: Boolean? = null,
        )

        data class IOSConfiguration(
            val disableAnimations: Boolean? = null,
            val snapshotKeyHonorModalViews: Boolean? = null,
        )
    }

    @JsonAnySetter
    fun setOtherField(key: String, other: Any?) {
        // Do nothing
    }

    data class ExecutionOrder(
        val continueOnFailure: Boolean? = true,
        val flowsOrder: List<String> = emptyList()
    )

    class StringList : ArrayList<String>() {

        companion object {

            @Suppress("unused")
            @JvmStatic
            @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
            fun parse(string: String): StringList {
                return StringList().apply {
                    add(string)
                }
            }
        }
    }

    companion object {
        val KNOWN_KEYS: Set<String> by lazy {
            WorkspaceConfig::class.declaredMemberProperties.map { it.name }.toSet()
        }
    }
}
