package maestro.cli.update

import maestro.cli.util.ChangeLogUtils
import maestro.cli.view.AnsiOutput
import maestro.cli.view.box

/**
 * Tells the user, on stderr, when a newer Maestro than this one is out. [ansi] is what the command line said
 * about colours, if it said anything.
 */
internal fun printUpdateNotice(ansi: Boolean?) {
    val newVersion = Updates.checkForUpdates() ?: return
    AnsiOutput.enable(ansi)
    Updates.fetchChangelogAsync()
    System.err.println()
    val changelog = Updates.getChangelog()
    val anchor = newVersion.toString().replace(".", "")
    System.err.println(
        listOf(
            "A new version of the Maestro CLI is available ($newVersion).\n",
            "See what's new:",
            "https://github.com/mobile-dev-inc/maestro/blob/main/CHANGELOG.md#$anchor",
            ChangeLogUtils.print(changelog),
            "Upgrade command:",
            "curl -Ls \"https://get.maestro.mobile.dev\" | bash\n",
            "Disable this update check by setting the environment variable MAESTRO_DISABLE_UPDATE_CHECK to \"true\".",
        ).joinToString("\n").box()
    )
}
