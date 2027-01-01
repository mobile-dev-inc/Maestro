package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.maestro3.commands.LoadedFlow
import maestro.flowexecutor.maestro3.commands.ScriptSyntax

/**
 * Turns a flow file into a checked flow, or into what is wrong with it. It executes nothing and needs no
 * device.
 *
 * @param scriptSyntax checks each script in the flow, so a typo is reported when the flow loads.
 */
internal class Loader(private val scriptSyntax: ScriptSyntax) {

    /**
     * Loads [flowFile]: its text when it has one, and else the file.
     *
     * Not built yet: the files its `runFlow` and `runScript` commands name are not read, so the flow has no
     * subflows.
     */
    fun load(flowFile: FlowFile): LoadResult {
        val files = WorkspaceFiles(flowFile.workspaceRoot)
        val text = flowFile.text ?: saved(flowFile, files)
            ?: return LoadResult.Invalid(listOf(Diagnostic(FailureCodes.FLOW_INVALID, "the flow file cannot be read", flowFile.path, 1, null)))
        val decoded = decode(text, flowFile.path, scriptSyntax) { files.mentioningFile(it) }
        val flow = decoded.flow ?: return LoadResult.Invalid(decoded.diagnostics)
        return LoadResult.Loaded(LoadedFlow(flow, subflows = emptyMap(), warnings = emptyList()))
    }

    /** The text of the flow file on disk, or null when it is not there or cannot be read. */
    private fun saved(flowFile: FlowFile, files: WorkspaceFiles): String? =
        when (val found = files.resolve(from = flowFile.path, reference = flowFile.path.toString())) {
            is Resolved.Inside -> files.read(found)
            Resolved.Outside, Resolved.Missing -> null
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
