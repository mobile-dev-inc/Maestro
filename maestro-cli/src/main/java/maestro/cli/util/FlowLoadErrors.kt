package maestro.cli.util

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowrunner.FlowSuiteLoadException
import maestro.flowrunner.InvalidFlowsException
import maestro.orchestra.error.ValidationError
import maestro.orchestra.yaml.YamlCommandReader
import java.nio.file.Path

/**
 * What to tell a person when flows do not load. The executor's own message says which file is wrong and
 * where. It does not say where the workspace root is, which the person needs when a flow refers to a file
 * outside it, because the root was worked out from the paths they gave and is written nowhere.
 */
internal object FlowLoadErrors {

    private const val PATH_OUTSIDE_WORKSPACE = "flow-path-outside-workspace"

    fun message(error: InvalidFlowException, root: Path): String =
        withRoot(error.message.orEmpty(), error.diagnostics, root)

    fun message(error: FlowSuiteLoadException, root: Path): String =
        withRoot(error.message.orEmpty(), (error as? InvalidFlowsException)?.diagnostics.orEmpty(), root)

    /**
     * The message for a run of one flow file that does not load: the one line such a run has always
     * printed, which names the problem and its place and nothing more. That line is worded by the YAML
     * reader, and a diagnostic does not carry its wording apart from the explanation after it, so the file
     * is read once more with that reader to get it. A file that reader accepts, such as one that refers to
     * a file outside the workspace, gets [message].
     */
    fun messageForOneFile(error: FlowSuiteLoadException, path: Path, root: Path): String {
        if (error !is InvalidFlowsException) return message(error, root)
        return try {
            YamlCommandReader.readCommands(path)
            message(error, root)
        } catch (asAlwaysWorded: ValidationError) {
            asAlwaysWorded.message
        } catch (@Suppress("TooGenericExceptionCaught") other: Exception) {
            message(error, root)
        }
    }

    fun withRoot(message: String, diagnostics: List<Diagnostic>, root: Path): String =
        if (diagnostics.any { it.code == PATH_OUTSIDE_WORKSPACE }) {
            "$message\n\nThe workspace root is $root. A flow can only refer to files inside it."
        } else {
            message
        }
}
