package maestro.cli.session

import maestro.orchestra.WorkspaceConfig
import maestro.orchestra.workspace.WorkspaceExecutionPlanner.ExecutionPlan
import maestro.orchestra.workspace.WorkspaceExecutionPlanner.FlowSequence

/**
 * A workspace config in the shape [MaestroSessionManager.newSession] takes it. A session reads only the
 * config's platform settings from the plan, so the plan names no flows.
 */
internal fun WorkspaceConfig.asSessionPlan(): ExecutionPlan =
    ExecutionPlan(flowsToRun = emptyList(), sequence = FlowSequence(emptyList()), workspaceConfig = this)
