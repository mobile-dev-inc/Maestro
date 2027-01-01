package maestro.flowexecutor.maestro3.loader

import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.maestro3.behavior.writeFiles
import maestro.flowexecutor.maestro3.executor.Maestro3FlowExecutor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

/** `readFlow` on a filesystem that exists only in memory: nothing it reads is on disk. */
class LoaderInMemoryTest {

    @Test
    fun `the loader reads through the path's own filesystem`() {
        val files = mapOf(
            "flow.yaml" to """
                appId: com.example
                ---
                - runFlow: flows/login.yaml
                - runScript: scripts/setup.js
            """,
            "flows/login.yaml" to """
                - tapOn: Login
            """,
            "scripts/setup.js" to """
                output.ready = true
            """,
        )

        Jimfs.newFileSystem(Configuration.unix()).use { inMemory ->
            val root = inMemory.getPath("/workspace")
            writeFiles(root, files)

            val info = try {
                Maestro3FlowExecutor().readFlow(FlowFile(root.resolve("flow.yaml"), root))
            } catch (invalid: InvalidFlowException) {
                fail("the flow in memory does not load: ${invalid.diagnostics.map { it.message }}", invalid)
            }

            assertThat(info.commands.map { it.name }).containsExactly("runFlow", "runScript").inOrder()
            assertThat(info.commands.first().subflow?.commands?.map { it.name }).containsExactly("tapOn")
            // The subflow and the script were found and read, through the filesystem the flow's path belongs to.
            assertThat(info.files).containsAtLeast(root.resolve("flows/login.yaml"), root.resolve("scripts/setup.js"))
        }
    }
}
