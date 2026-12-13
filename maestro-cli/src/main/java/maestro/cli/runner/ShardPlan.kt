package maestro.cli.runner

import maestro.cli.CliError
import maestro.cli.engine.FlowPlan
import kotlin.math.roundToInt

/**
 * How the flows of a run are spread over devices. Each of the [shards] is what one device runs: the groups of
 * a plan, or part of them.
 *
 * `--shard-split N` deals the flows out to N devices, and `--shard-all N` runs all of them on each of N
 * devices. Flows that have to run in a given order stay together, so they are not spread at all.
 */
internal class ShardPlan(
    val shards: List<List<FlowPlan.Group>>,
    /** What the user is told about the spread before the flows run, when there is something to tell. */
    val warning: String?,
    val notice: String?,
    /** How many flows there are to spread. */
    val flowCount: Int,
) {

    companion object {

        /** How many devices the options ask for. */
        fun requested(shardSplit: Int?, shardAll: Int?): Int = shardSplit ?: shardAll ?: 1

        /**
         * Throws [CliError] when the flows cannot be spread as asked. Whether there are devices enough for it
         * is the caller's to see to: [requested] says how many it takes.
         */
        fun of(plan: FlowPlan, shardSplit: Int?, shardAll: Int?): ShardPlan {
            val requested = requested(shardSplit, shardAll)
            val inOrder = plan.groups.filter { it.ordered }.flatMap { it.flows }
            val free = plan.groups.filter { !it.ordered }.flatMap { it.flows }
            if (inOrder.isEmpty() && free.isEmpty()) throw CliError("No flows returned from the tag filter used")
            if (requested > 1 && inOrder.isNotEmpty()) throw CliError("Cannot run sharded tests with sequential execution")

            val onlyInOrder = inOrder.isNotEmpty() && free.isEmpty()
            val count = when {
                onlyInOrder -> 1
                shardAll == null -> requested.coerceAtMost(free.size)
                else -> requested
            }

            val warning = if (shardAll == null && requested > free.size) {
                "Requested $requested shards, " +
                    "but it cannot be higher than the number of flows (${free.size}). " +
                    "Will use $count shards instead."
            } else {
                null
            }

            val shards = when {
                count <= 1 -> listOf(plan.groups)
                shardAll != null -> List(count) { plan.groups }
                else -> free.withIndex().groupBy { it.index % count }.values.map { dealt ->
                    listOf(FlowPlan.Group(stopOnFailure = false, flows = dealt.map { it.value }, ordered = false))
                }
            }

            val flowCount = if (onlyInOrder) inOrder.size else free.size
            val notice = when {
                shardAll != null -> "Will run $count shards, with all $flowCount flows in each shard"
                shardSplit != null -> {
                    val flowsPerShard = (flowCount.toFloat() / count).roundToInt()
                    val prefix = if (flowCount % count != 0) "approx. " else ""
                    "Will split $flowCount flows across $count shards (${prefix}$flowsPerShard flows per shard)"
                }
                else -> null
            }
            return ShardPlan(shards, warning, notice, flowCount)
        }
    }
}
