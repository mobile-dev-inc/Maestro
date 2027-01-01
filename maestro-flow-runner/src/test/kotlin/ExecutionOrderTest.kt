package maestro.flowrunner

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.name
import kotlin.io.path.writeText

/**
 * The cases of `ExecutionOrderPlannerTest`, twice: against [Workspace.loadFlowSuite], with flow files on
 * disk, and against [order] directly, with maps built by hand. Each test keeps the name it has there.
 */
internal class ExecutionOrderTest {

    /** What one case expects: the names of the ordered flows, in order. The rest of the flows are the other flows. */
    abstract inner class Cases {

        /** The names of the ordered flows, for flows with these names and this order. */
        abstract fun orderedNames(flowNames: List<String>, flowsOrder: List<String>): List<String>

        /** The names of the flows that are not ordered. */
        abstract fun otherNames(flowNames: List<String>, flowsOrder: List<String>): List<String>

        @Test
        fun `if the paths are already in sequence it should return the sequence`() {
            assertThat(orderedNames(listOf("flowA", "flowB"), listOf("flowA", "flowB"))).containsExactly("flowA", "flowB").inOrder()
        }

        @Test
        fun `if the paths are not in sequence it should return in the correct sequence`() {
            assertThat(orderedNames(listOf("flowA", "flowB"), listOf("flowB", "flowA"))).containsExactly("flowB", "flowA").inOrder()
        }

        @Test
        fun `if there are more paths then the sequence it should return in only those in the sequence in the correct order`() {
            val flowNames = listOf("flowA", "flowB", "flowC")
            val flowsOrder = listOf("flowC", "flowA")

            assertThat(orderedNames(flowNames, flowsOrder)).containsExactly("flowC", "flowA").inOrder()
            assertThat(otherNames(flowNames, flowsOrder)).containsExactly("flowB")
        }

        @Test
        @Suppress("MaxLineLength", "MaximumLineLength") // The name the case has in the planner's test.
        fun `if there are less paths then the sequence it should return in only those in the sequence in the correct order if the missing are after all the paths in the sequence`() {
            val flowNames = listOf("flowA", "flowB", "flowC")
            val flowsOrder = listOf("flowC", "flowA", "flowD")

            assertThat(orderedNames(flowNames, flowsOrder)).containsExactly("flowC", "flowA").inOrder()
        }

        @Test
        fun `if there are less paths then the sequence it should return error if the missing are not after all present`() {
            val errorX = assertThrows<FlowSuiteLoadException> {
                orderedNames(listOf("flowA", "flowB", "flowC"), listOf("flowG", "flowC", "flowD", "flowA"))
            }
            val errorY = assertThrows<FlowSuiteLoadException> {
                orderedNames(listOf("flowA"), listOf("flowE", "flowC", "flowD", "flowA"))
            }

            assertThat(errorX).hasMessageThat().isEqualTo("Could not find flows needed for execution in order: flowG, flowD")
            assertThat(errorY).hasMessageThat().isEqualTo("Could not find flows needed for execution in order: flowE, flowC, flowD")
        }

        @Test
        fun `if the sequence is empty it should return an empty list`() {
            val flowNames = listOf("flowA", "flowB", "flowC")

            assertThat(orderedNames(flowNames, emptyList())).isEmpty()
            assertThat(otherNames(flowNames, emptyList())).containsExactly("flowA", "flowB", "flowC")
        }

        @Test
        fun `if no paths are present in the sequence it should return an empty list`() {
            val flowNames = listOf("flowA", "flowB", "flowC")
            val flowsOrder = listOf("flowE", "flowD")

            assertThat(orderedNames(flowNames, flowsOrder)).isEmpty()
            assertThat(otherNames(flowNames, flowsOrder)).containsExactly("flowA", "flowB", "flowC")
        }
    }

    @Nested
    inner class `through loadFlowSuite` : Cases() {

        @TempDir
        lateinit var folder: Path

        private var workspaces = 0

        override fun orderedNames(flowNames: List<String>, flowsOrder: List<String>) = suite(flowNames, flowsOrder).orderedFlows.names()

        override fun otherNames(flowNames: List<String>, flowsOrder: List<String>) = suite(flowNames, flowsOrder).otherFlows.names()

        private fun suite(flowNames: List<String>, flowsOrder: List<String>): FlowSuite {
            // A case may load more than one suite, and each gets a workspace of its own.
            val root = folder.resolve("workspace-${workspaces++}").createDirectories()
            flowNames.forEach { root.resolve("$it.yaml").writeText("appId: com.example.app\n---\n- launchApp\n") }
            val config = FlowSuiteConfig(executionOrder = ExecutionOrder(flowsOrder))
            return Workspace(root).loadFlowSuite(config, FlowReadingExecutor())
        }

        private fun List<FlowFile>.names() = map { it.path.name.removeSuffix(".yaml") }
    }

    @Nested
    inner class `against order directly` : Cases() {

        override fun orderedNames(flowNames: List<String>, flowsOrder: List<String>) =
            orderOf(flows(flowNames), ExecutionOrder(flowsOrder)).orderedFlows.names()

        override fun otherNames(flowNames: List<String>, flowsOrder: List<String>) =
            orderOf(flows(flowNames), ExecutionOrder(flowsOrder)).otherFlows.names()

        @Test
        fun `no execution order leaves every flow among the other flows`() {
            val suite = orderOf(flows(listOf("flowA", "flowB")), executionOrder = null)

            assertThat(suite.orderedFlows).isEmpty()
            assertThat(suite.otherFlows.names()).containsExactly("flowA", "flowB").inOrder()
        }

        @Test
        fun `the other flows keep the order of the map`() {
            val suite = orderOf(flows(listOf("flowD", "flowA", "flowC", "flowB")), ExecutionOrder(listOf("flowC")))

            assertThat(suite.otherFlows.names()).containsExactly("flowD", "flowA", "flowB").inOrder()
        }

        @Test
        fun `a name is matched against the flow's name and not its file`() {
            val renamed = mapOf(file("flowCWithCustomName") to flowInfo("flowC"), file("flowA") to flowInfo("flowA"))

            val suite = orderOf(renamed, ExecutionOrder(listOf("flowC")))

            assertThat(suite.orderedFlows.names()).containsExactly("flowCWithCustomName")
        }

        @Test
        fun `when two flows have the same name the later one is ordered and the earlier one is not`() {
            val sameName = mapOf(file("first") to flowInfo("login"), file("second") to flowInfo("login"))

            val suite = orderOf(sameName, ExecutionOrder(listOf("login")))

            assertThat(suite.orderedFlows.names()).containsExactly("second")
            assertThat(suite.otherFlows.names()).containsExactly("first")
        }

        @Test
        fun `names after the first one that matches no flow are dropped without an error`() {
            val suite =
                orderOf(flows(listOf("flowA", "flowB", "flowC")), ExecutionOrder(listOf("flowA", "flowX", "flowB")))

            assertThat(suite.orderedFlows.names()).containsExactly("flowA")
            assertThat(suite.otherFlows.names()).containsExactly("flowB", "flowC").inOrder()
        }

        @Test
        fun `a name written twice orders no flow`() {
            val suite = orderOf(flows(listOf("flowA", "flowB")), ExecutionOrder(listOf("flowA", "flowA", "flowB")))

            assertThat(suite.orderedFlows).isEmpty()
            assertThat(suite.otherFlows.names()).containsExactly("flowA", "flowB").inOrder()
        }

        @Test
        fun `a name written twice after the names that are followed changes nothing`() {
            val suite = orderOf(flows(listOf("flowA", "flowB")), ExecutionOrder(listOf("flowA", "flowB", "flowA")))

            assertThat(suite.orderedFlows.names()).containsExactly("flowA", "flowB").inOrder()
        }

        @Test
        fun `the suite carries the order's continueOnFailure`() {
            val flows = flows(listOf("flowA"))

            assertThat(orderOf(flows, ExecutionOrder(listOf("flowA"), continueOnFailure = false)).orderedFlowsContinueOnFailure).isFalse()
            assertThat(orderOf(flows, ExecutionOrder(listOf("flowA"), continueOnFailure = true)).orderedFlowsContinueOnFailure).isTrue()
            assertThat(orderOf(flows, ExecutionOrder(listOf("flowA"))).orderedFlowsContinueOnFailure).isTrue()
        }

        @Test
        fun `a flow listed twice is among the other flows twice`() {
            val flows = flows(listOf("flowA", "flowB"))
            val (flowA, flowB) = flows.keys.toList()

            val suite = order(listOf(flowA, flowB, flowA), flows, ExecutionOrder(listOf("flowB")))

            assertThat(suite.orderedFlows).containsExactly(flowB)
            assertThat(suite.otherFlows).containsExactly(flowA, flowA)
        }

        @Test
        fun `a flow listed twice that the order names is ordered once and is not among the other flows`() {
            val flows = flows(listOf("flowA", "flowB"))
            val (flowA, flowB) = flows.keys.toList()

            val suite = order(listOf(flowA, flowB, flowA, flowB), flows, ExecutionOrder(listOf("flowA")))

            assertThat(suite.orderedFlows).containsExactly(flowA)
            assertThat(suite.otherFlows).containsExactly(flowB, flowB)
        }

        /** Orders flows that are each listed once, in the order of the map. */
        private fun orderOf(flows: Map<FlowFile, FlowInfo>, executionOrder: ExecutionOrder?): FlowSuite =
            order(flows.keys.toList(), flows, executionOrder)

        private fun flows(names: List<String>): Map<FlowFile, FlowInfo> = names.associate { file(it) to flowInfo(it) }

        private fun file(name: String) = FlowFile(path = Path("/workspace/$name.yaml"), workspaceRoot = Path("/workspace"))

        private fun List<FlowFile>.names() = map { it.path.name.removeSuffix(".yaml") }
    }
}
