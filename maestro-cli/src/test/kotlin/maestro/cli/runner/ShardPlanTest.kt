package maestro.cli.runner

import com.google.common.truth.Truth.assertThat
import maestro.cli.CliError
import maestro.cli.engine.FlowPlan
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Paths

class ShardPlanTest {

    private fun flows(vararg names: String) = names.map { FlowPlan.Flow(path = Paths.get("/flows/$it.yaml"), url = null, name = it) }

    private fun plan(vararg names: String, inOrder: List<String> = emptyList()) = FlowPlan(
        groups = listOfNotNull(
            FlowPlan.Group(stopOnFailure = true, flows = flows(*inOrder.toTypedArray()), ordered = true).takeIf { inOrder.isNotEmpty() },
            FlowPlan.Group(stopOnFailure = false, flows = flows(*names), ordered = false).takeIf { names.isNotEmpty() },
        ),
        workspace = null,
    )

    private fun ShardPlan.names() = shards.map { groups -> groups.flatMap { group -> group.flows.map { it.name } } }

    @Test
    fun `without an option the flows run on one device, as the plan has them`() {
        val plan = plan("c", "d", inOrder = listOf("a", "b"))

        val shards = ShardPlan.of(plan, shardSplit = null, shardAll = null)

        assertThat(shards.shards).containsExactly(plan.groups)
        assertThat(shards.notice).isNull()
        assertThat(shards.warning).isNull()
    }

    @Test
    fun `--shard-split deals the flows out to the devices`() {
        val shards = ShardPlan.of(plan("a", "b", "c", "d", "e"), shardSplit = 2, shardAll = null)

        assertThat(shards.names()).containsExactly(listOf("a", "c", "e"), listOf("b", "d")).inOrder()
        assertThat(shards.notice).isEqualTo("Will split 5 flows across 2 shards (approx. 3 flows per shard)")
        assertThat(shards.flowCount).isEqualTo(5)

        assertThat(ShardPlan.of(plan("a", "b", "c", "d"), shardSplit = 2, shardAll = null).notice)
            .isEqualTo("Will split 4 flows across 2 shards (2 flows per shard)")
    }

    @Test
    fun `--shard-split takes no more devices than there are flows, and says so`() {
        val shards = ShardPlan.of(plan("a", "b"), shardSplit = 3, shardAll = null)

        assertThat(shards.names()).containsExactly(listOf("a"), listOf("b")).inOrder()
        assertThat(shards.warning)
            .isEqualTo("Requested 3 shards, but it cannot be higher than the number of flows (2). Will use 2 shards instead.")
        assertThat(shards.notice).isEqualTo("Will split 2 flows across 2 shards (1 flows per shard)")
    }

    @Test
    fun `--shard-all runs every flow on each device`() {
        val shards = ShardPlan.of(plan("a"), shardSplit = null, shardAll = 3)

        assertThat(shards.names()).containsExactly(listOf("a"), listOf("a"), listOf("a"))
        assertThat(shards.notice).isEqualTo("Will run 3 shards, with all 1 flows in each shard")
        assertThat(shards.warning).isNull()
        assertThat(ShardPlan.requested(shardSplit = null, shardAll = 3)).isEqualTo(3)
    }

    @Test
    fun `flows that run in order are not spread over devices`() {
        val error = assertThrows<CliError> { ShardPlan.of(plan("c", inOrder = listOf("a", "b")), shardSplit = 2, shardAll = null) }
        assertThat(error).hasMessageThat().isEqualTo("Cannot run sharded tests with sequential execution")

        // One device is no spread.
        val shards = ShardPlan.of(plan(inOrder = listOf("a", "b")), shardSplit = 1, shardAll = null)
        assertThat(shards.names()).containsExactly(listOf("a", "b"))
        assertThat(shards.notice).isEqualTo("Will split 2 flows across 1 shards (2 flows per shard)")
    }

    @Test
    fun `a plan without flows is an error`() {
        val error = assertThrows<CliError> { ShardPlan.of(FlowPlan(groups = emptyList(), workspace = null), shardSplit = null, shardAll = null) }

        assertThat(error).hasMessageThat().isEqualTo("No flows returned from the tag filter used")
    }
}
