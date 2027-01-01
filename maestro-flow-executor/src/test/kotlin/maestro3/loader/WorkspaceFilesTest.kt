package maestro.flowexecutor.maestro3.loader

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.maestro3.behavior.inWorkspace
import maestro.flowexecutor.maestro3.commands.MentioningFile
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Where a path written in a flow or a script leads, against real files and real symbolic links on disk.
 *
 * A workspace is a temp folder, and "outside" is a second temp folder beside it. On macOS the temp folder is
 * itself behind a link, so an expected path is the real one.
 *
 * A case about a path that is refused first shows a path that is found. Workspace files that found nothing
 * would otherwise pass it.
 */
class WorkspaceFilesTest {

    @Test
    fun `a relative path resolves from the file that mentions it`() {
        val files = mapOf(
            "flows/login.yaml" to "- runFlow: shared/setup.yaml",
            "flows/shared/setup.yaml" to "- tapOn: Beside the flow",
            "shared/setup.yaml" to "- tapOn: At the root",
        )

        inWorkspace(files) { root ->
            val workspace = WorkspaceFiles(root)

            val resolved = workspace.resolve(from = root.resolve("flows/login.yaml"), reference = "shared/setup.yaml")

            assertThat(realPathOf(resolved)).isEqualTo(root.toRealPath().resolve("flows/shared/setup.yaml"))
            assertThat(workspace.read(resolved as Resolved.Inside)).isEqualTo("- tapOn: Beside the flow")
        }
    }

    @Test
    fun `a path that climbs out of the root is rejected`() {
        inWorkspace(mapOf("flow.yaml" to "- runFlow: inside.yaml", "inside.yaml" to "- tapOn: A")) { root ->
            inWorkspace(mapOf("x.yaml" to "- tapOn: A")) { outside ->
                val workspace = WorkspaceFiles(root)
                val flow = root.resolve("flow.yaml")

                assertThat(realPathOf(workspace.resolve(flow, "inside.yaml"))).isEqualTo(root.toRealPath().resolve("inside.yaml"))
                assertThat(workspace.resolve(flow, "../${outside.fileName}/x.yaml")).isEqualTo(Resolved.Outside)
            }
        }
    }

    @Test
    fun `a symbolic link inside the root that points outside is rejected`() {
        inWorkspace(mapOf("x.yaml" to "- tapOn: A")) { outside ->
            val files = mapOf("flow.yaml" to "- runFlow: linked.yaml", "inside.yaml" to "- tapOn: A")
            val links = mapOf("linked.yaml" to outside.resolve("x.yaml"), "alias.yaml" to Path.of("inside.yaml"))

            inWorkspace(files, links) { root ->
                val workspace = WorkspaceFiles(root)
                val flow = root.resolve("flow.yaml")

                assertThat(realPathOf(workspace.resolve(flow, "alias.yaml"))).isEqualTo(root.toRealPath().resolve("inside.yaml"))
                assertThat(workspace.resolve(flow, "linked.yaml")).isEqualTo(Resolved.Outside)
            }
        }
    }

    @Test
    fun `an absolute path inside the root is accepted`() {
        inWorkspace(mapOf("flows/login.yaml" to "- tapOn: A", "shared/setup.yaml" to "- tapOn: B")) { root ->
            val workspace = WorkspaceFiles(root)

            val resolved = workspace.resolve(from = root.resolve("flows/login.yaml"), reference = root.resolve("shared/setup.yaml").toString())

            assertThat(realPathOf(resolved)).isEqualTo(root.toRealPath().resolve("shared/setup.yaml"))
        }
    }

    @Test
    fun `a root that is itself a link is compared by real path`() {
        inWorkspace(mapOf("flow.yaml" to "- runFlow: sub.yaml", "sub.yaml" to "- tapOn: A")) { real ->
            inWorkspace(emptyMap(), links = mapOf("workspace" to real)) { holder ->
                val root = holder.resolve("workspace")

                val resolved = WorkspaceFiles(root).resolve(from = root.resolve("flow.yaml"), reference = "sub.yaml")

                assertThat(realPathOf(resolved)).isEqualTo(real.toRealPath().resolve("sub.yaml"))
            }
        }
    }

    @Test
    fun `a file that is not there is reported as missing, not as outside the root`() {
        inWorkspace(mapOf("flow.yaml" to "- runFlow: gone.yaml", "here.yaml" to "- tapOn: A")) { root ->
            val workspace = WorkspaceFiles(root)
            val flow = root.resolve("flow.yaml")

            assertThat(realPathOf(workspace.resolve(flow, "here.yaml"))).isEqualTo(root.toRealPath().resolve("here.yaml"))
            assertThat(workspace.resolve(flow, "gone.yaml")).isEqualTo(Resolved.Missing)
            assertThat(workspace.resolve(flow, "folder/gone.yaml")).isEqualTo(Resolved.Missing)
        }
    }

    @Test
    fun `a read outside the root gives nothing`() {
        inWorkspace(mapOf("secret.txt" to "outside")) { outside ->
            val files = mapOf("scripts/upload.js" to "// uploads a file", "scripts/avatar.txt" to "inside")
            val links = mapOf("scripts/linked.txt" to outside.resolve("secret.txt"))

            inWorkspace(files, links) { root ->
                val workspace = WorkspaceFiles(root)
                val script = workspace.mentioningFile(root.resolve("scripts/upload.js"))

                assertThat(workspace.readBytes(from = script, reference = "avatar.txt")?.decodeToString()).isEqualTo("inside")
                assertThat(workspace.readBytes(from = script, reference = "../../${outside.fileName}/secret.txt")).isNull()
                assertThat(workspace.readBytes(from = script, reference = outside.resolve("secret.txt").toString())).isNull()
                assertThat(workspace.readBytes(from = script, reference = "linked.txt")).isNull()
            }
        }
    }

    @Test
    fun `a path under a linked folder that points outside is outside, where no file is there too`() {
        inWorkspace(mapOf("x.yaml" to "- tapOn: A")) { outside ->
            val files = mapOf("flow.yaml" to "- runFlow: shared/x.yaml", "real/x.yaml" to "- tapOn: A")
            val links = mapOf("shared" to outside, "alias" to Path.of("real"))

            inWorkspace(files, links) { root ->
                val workspace = WorkspaceFiles(root)
                val flow = root.resolve("flow.yaml")

                assertThat(realPathOf(workspace.resolve(flow, "alias/x.yaml"))).isEqualTo(root.toRealPath().resolve("real/x.yaml"))
                assertThat(workspace.resolve(flow, "alias/gone.yaml")).isEqualTo(Resolved.Missing)
                assertThat(workspace.resolve(flow, "shared/x.yaml")).isEqualTo(Resolved.Outside)
                assertThat(workspace.resolve(flow, "shared/gone.yaml")).isEqualTo(Resolved.Outside)
                assertThat(workspace.resolve(flow, "shared/deeper/gone.yaml")).isEqualTo(Resolved.Outside)
            }
        }
    }

    @Test
    fun `a folder where a file is expected is missing`() {
        inWorkspace(mapOf("flow.yaml" to "- runFlow: flows", "flows/login.yaml" to "- tapOn: A")) { root ->
            val workspace = WorkspaceFiles(root)
            val flow = root.resolve("flow.yaml")

            assertThat(realPathOf(workspace.resolve(flow, "flows/login.yaml"))).isEqualTo(root.toRealPath().resolve("flows/login.yaml"))
            assertThat(workspace.resolve(flow, "flows")).isEqualTo(Resolved.Missing)
        }
    }

    @Test
    fun `a read from a file the workspace did not mark gives nothing`() {
        inWorkspace(mapOf("upload.js" to "// uploads a file", "avatar.txt" to "inside")) { root ->
            val workspace = WorkspaceFiles(root)
            val notMarked = object : MentioningFile {}

            assertThat(workspace.readBytes(workspace.mentioningFile(root.resolve("upload.js")), "avatar.txt")?.decodeToString()).isEqualTo("inside")
            assertThat(workspace.readBytes(from = notMarked, reference = "avatar.txt")).isNull()
            assertThat(workspace.readBytes(from = notMarked, reference = root.resolve("avatar.txt").toString())).isNull()
        }
    }

    @Test
    fun `a link to nothing is missing`() {
        val links = mapOf("dangling.yaml" to Path.of("gone.yaml"), "login.yaml" to Path.of("real.yaml"))

        inWorkspace(mapOf("flow.yaml" to "- runFlow: dangling.yaml", "real.yaml" to "- tapOn: A"), links) { root ->
            val workspace = WorkspaceFiles(root)
            val flow = root.resolve("flow.yaml")

            assertThat(realPathOf(workspace.resolve(flow, "login.yaml"))).isEqualTo(root.toRealPath().resolve("real.yaml"))
            assertThat(workspace.resolve(flow, "dangling.yaml")).isEqualTo(Resolved.Missing)
        }
    }

    /** Unsaved text has a path too, and so may its workspace. Nothing of either has to be on disk. */
    @Test
    fun `a workspace that is not on disk still tells missing from outside`() {
        val root = Path.of("no-such-workspace-${System.nanoTime()}")
        val workspace = WorkspaceFiles(root)
        val flow = root.resolve("flows/flow.yaml")

        assertThat(workspace.resolve(flow, "login.yaml")).isEqualTo(Resolved.Missing)
        assertThat(workspace.resolve(flow, "../login.yaml")).isEqualTo(Resolved.Missing)
        assertThat(workspace.resolve(flow, "../../login.yaml")).isEqualTo(Resolved.Outside)
    }

    @Test
    fun `a read of a file that cannot be opened gives nothing`() {
        inWorkspace(mapOf("upload.js" to "// uploads a file", "avatar.txt" to "inside", "locked.txt" to "inside")) { root ->
            val workspace = WorkspaceFiles(root)
            val script = workspace.mentioningFile(root.resolve("upload.js"))
            val locked = root.resolve("locked.txt")
            Files.setPosixFilePermissions(locked, emptySet())
            assumeFalse(Files.isReadable(locked), "whoever executes the tests can open any file")

            assertThat(workspace.readBytes(from = script, reference = "avatar.txt")?.decodeToString()).isEqualTo("inside")
            assertThat(workspace.readBytes(from = script, reference = "locked.txt")).isNull()
        }
    }

    /** The real path of what was found inside the workspace, or null when the path led outside it or nowhere. */
    private fun realPathOf(resolved: Resolved): Path? = (resolved as? Resolved.Inside)?.realPath
}
