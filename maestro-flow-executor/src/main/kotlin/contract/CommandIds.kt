package maestro.flowexecutor.contract

/**
 * Builds command ids from where a command is, so [FlowExecutor.readFlow] and [FlowExecutor.execute] give
 * the same command the same id without sharing any state.
 *
 * An id is a list of segments joined by `/`. A segment is `<section>.<index>`: the list the command is in,
 * and its zero-based position in that list. A command inside another command, or inside a subflow, has its
 * parent's id in front of its own segment. For a subflow's commands the parent is the command that runs the
 * subflow, so a subflow used twice gives two different sets of ids.
 *
 * For example, `commands.2/commands.0/children.1` is the second child of the first command of the subflow
 * run by the third top-level command.
 */
object CommandIds {

    /** The list a command is in. [label] is how the section is written in an id. */
    enum class Section(val label: String) {
        /** A flow's or a subflow's hook that executes before its commands. */
        OnFlowStart("onFlowStart"),

        /** A flow's or a subflow's commands. */
        Commands("commands"),

        /** A flow's or a subflow's hook that executes after its commands. */
        OnFlowComplete("onFlowComplete"),

        /** The commands written inside another command (see [CommandInfo.children]). */
        Children("children"),
    }

    /**
     * The id of the command at [index] in [section].
     *
     * @param index the command's zero-based position in its list.
     * @param parentId the id of the command this one is inside, or of the command that runs the subflow this
     * one is in. Null for a command of the top-level flow.
     * @throws IllegalArgumentException when [index] is negative.
     */
    fun of(section: Section, index: Int, parentId: String? = null): String {
        require(index >= 0) { "A command's index cannot be negative, but was $index" }
        val segment = "${section.label}.$index"
        return if (parentId == null) segment else "$parentId/$segment"
    }
}
