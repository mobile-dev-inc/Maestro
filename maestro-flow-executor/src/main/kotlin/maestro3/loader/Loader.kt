package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.maestro3.commands.LoadedFlow
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.ScriptSyntax

/**
 * Turns a flow file into a checked flow, or into what is wrong with it. It executes nothing and needs no
 * device.
 *
 * @param scriptSyntax checks each script in the flow, so a typo is reported when the flow loads.
 */
internal class Loader(private val scriptSyntax: ScriptSyntax) {

    /**
     * Loads [flowFile]: its text when it has one, and else the file, and then every file its `runFlow` and
     * `runScript` commands name, and theirs.
     *
     * The flow's own path is held to the workspace root like any other, whether or not it has text. A saved
     * flow has to name the app it tests. Unsaved text need not, and neither does a file another flow executes.
     *
     * Every flow file finds what it names from the folder of the real file, so a flow file that is a link looks
     * beside what the link points at, as a subflow does. The flow is still reported by the path it was given.
     */
    fun load(flowFile: FlowFile): LoadResult {
        val files = WorkspaceFiles(flowFile.workspaceRoot)
        val found = files.resolve(flowFile.path)
        val text = when (found) {
            is Resolved.Inside -> flowFile.text ?: files.read(found)
            Resolved.Missing -> flowFile.text
            Resolved.Outside -> null
        }
        val ownPath = (found as? Resolved.Inside)?.realPath ?: flowFile.path.normalize()
        val decoded = text?.let { decode(it, flowFile.path, scriptSyntax, files.mentioningFile(ownPath)) }
            ?: Decoded(null, listOf(problem(flowFile, notRead(found))))
        val flow = decoded.flow ?: return LoadResult.Invalid(decoded.diagnostics)

        val linking = Linking(files) { written, file -> decode(written, file, scriptSyntax, files.mentioningFile(file)) }
        val linked = linking.flow(flow, chain = listOf(Reached(ownPath, flowFile.path.fileName.toString())))
        val namesNoApp = problem(flowFile, NO_APP_ID, Maestro3FailureCodes.APP_ID_MISSING)
            .takeIf { flowFile.text == null && flow.header.appId == null }
        val problems = listOfNotNull(namesNoApp) + linking.diagnostics
        return if (problems.isEmpty()) {
            LoadResult.Loaded(LoadedFlow(linked, linking.subflows, warnings = emptyList()))
        } else {
            LoadResult.Invalid(problems)
        }
    }

    /** Why a flow file with no text to use in its place was not read. */
    private fun notRead(found: Resolved): String = when (found) {
        is Resolved.Inside -> "the flow file cannot be read"
        Resolved.Missing -> "there is no flow file at this path"
        Resolved.Outside -> "the flow file is outside the workspace root"
    }

    private fun problem(flowFile: FlowFile, message: String, code: String = FailureCodes.FLOW_INVALID) =
        Diagnostic(code, message, flowFile.path, 1, null)

    private companion object {
        const val NO_APP_ID = "a saved flow names the app it tests: write `appId` in its header"
    }
}

/** What came of loading a flow. */
internal sealed interface LoadResult {
    /** The flow and every subflow it reaches are checked. */
    data class Loaded(val flow: LoadedFlow) : LoadResult

    /**
     * The flow does not load.
     *
     * @property diagnostics every problem found, each with its file and line.
     */
    data class Invalid(val diagnostics: List<Diagnostic>) : LoadResult
}
