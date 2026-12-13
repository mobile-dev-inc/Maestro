package maestro.cli.insights

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import maestro.cli.util.CiUtils
import maestro.cli.util.EnvUtils
import maestro.cli.view.AnsiOutput
import maestro.cli.view.box
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The Notification system for Test Analysis.
 *  - Uses configuration from $XDG_CONFIG_HOME/maestro/analyze-notification.json.
 */
internal object AnalysisNotification {
    private const val MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED = "MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED"
    private val disabled: Boolean
        get() = System.getenv(MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED) == "true"

    private val notificationStatePath: Path = EnvUtils.xdgStateHome().resolve("analyze-notification.json")

    private val JSON = jacksonObjectMapper().apply {
        registerModule(JavaTimeModule())
        enable(SerializationFeature.INDENT_OUTPUT)
    }
    private val shouldNotNotify: Boolean
        get() {
            if (CiUtils.getCiProvider() != null) {
                return true
            }

            return disabled || (notificationStatePath.exists() && notificationState.acknowledged)
        }

    private val notificationState: AnalysisNotificationState
        get() = JSON.readValue<AnalysisNotificationState>(notificationStatePath.readText())

    /** Tells of the feature once. [ansi] is what the command line said about colours, if it said anything. */
    fun maybeNotify(ansi: Boolean?) {
        if (shouldNotNotify) return

        // Whoever ran the command, what the client says after it is coloured by the client's rule.
        AnsiOutput.enable(ansi)

        println(
            listOf(
                "Try out our new Analyze with Ai feature.\n",
                "See what's new:",
                "> https://maestro.mobile.dev/cli/test-suites-and-reports#analyze",
                "Analyze command:",
                "$ maestro test flow-file.yaml --analyze | bash\n",
                "To disable this notification, set $MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED environment variable to \"true\" before running Maestro."
            ).joinToString("\n").box()
        )
        ack();
    }

    private fun ack() {
        val state = AnalysisNotificationState(
            acknowledged = true
        )

        val stateJson = JSON.writeValueAsString(state)
        notificationStatePath.parent.createDirectories()
        notificationStatePath.writeText(stateJson + "\n")
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class AnalysisNotificationState(
    val acknowledged: Boolean = false
)
