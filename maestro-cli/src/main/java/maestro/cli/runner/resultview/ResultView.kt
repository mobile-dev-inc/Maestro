package maestro.cli.runner.resultview

/** Shows one flow as it runs. It is given the whole of what there is to show each time something changes. */
internal interface ResultView {
    fun setState(state: UiState)
}

internal sealed class UiState {

    /** The flow could not go on, for a reason that is none of its commands failing. */
    class Error(val message: String) : UiState()

    class Running(val flow: FlowProgress) : UiState()
}
