package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.maestro3.commands.LoadedFlow
import maestro.flowexecutor.maestro3.commands.ScriptSyntax

/**
 * Turns a flow file into a checked flow, or into what is wrong with it. It executes nothing and needs no
 * device.
 *
 * @param scriptSyntax checks each script in the flow, so a typo is reported when the flow loads.
 */
@Suppress("UnusedPrivateProperty") // Not built yet. The constructor is the class's final one.
internal class Loader(private val scriptSyntax: ScriptSyntax) {

    /**
     * Loads [flowFile] and every flow it reaches through `runFlow`.
     *
     * Not built yet: no flow loads, and the one problem reported is "not built".
     */
    fun load(flowFile: FlowFile): LoadResult =
        LoadResult.Invalid(listOf(Diagnostic("not_built", "not built", flowFile.path, 1, null)))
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
