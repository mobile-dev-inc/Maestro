package maestro.cli.promotion

import maestro.cli.util.CiUtils
import maestro.cli.util.PrintUtils
import maestro.cli.view.cyan
import maestro.cli.view.green
import maestro.cli.view.greenBox
import java.time.LocalDate

/**
 * What `maestro test` says about Maestro Cloud: at most once a day each, never in CI, and not to someone who
 * has used the cloud in the last three days.
 */
internal object CloudPromotion {

    /** Before a run of many flows. */
    fun fasterResults() = show(
        "fasterResults",
        "Get results faster by ${"executing flows in parallel".cyan()} on Maestro Cloud virtual devices. Run: \n${COMMAND.green()}",
    )

    /** After a run with flows that failed. */
    fun debug() = show(
        "debug",
        "Debug tests faster by easy access to ${"test recordings, maestro logs, screenshots, and more".cyan()}.\n\nRun your flows on Maestro Cloud:\n${COMMAND.green()}",
    )

    private const val COMMAND = "maestro cloud app_file flows_folder/"

    private fun show(key: String, message: String) {
        if (CiUtils.getCiProvider() != null) return

        val state = PromotionStateManager()
        val today = LocalDate.now().toString()
        if (state.getLastShownDate(key) == today) return
        if (state.wasCloudCommandUsedWithinDays(3)) return

        PrintUtils.info(message.greenBox())
        state.setLastShownDate(key, today)
    }
}
