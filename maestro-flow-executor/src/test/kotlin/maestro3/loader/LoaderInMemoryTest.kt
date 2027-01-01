package maestro.flowexecutor.maestro3.loader

import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.maestro3.behavior.writeFiles
import maestro.flowexecutor.maestro3.commands.ScriptSyntax
import org.junit.jupiter.api.Test

/** The loader on a filesystem that exists only in memory: nothing it reads is on disk. */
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

            val result = Loader(ScriptSyntax { null }).load(FlowFile(root.resolve("flow.yaml"), root))

            assertThat(result).isInstanceOf(LoadResult.Loaded::class.java)
            assertThat((result as LoadResult.Loaded).flow.subflows.keys).containsExactly(root.resolve("flows/login.yaml"))
        }
    }
}
