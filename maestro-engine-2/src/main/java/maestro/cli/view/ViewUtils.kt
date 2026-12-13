package maestro.cli.view

import org.jline.jansi.Ansi

fun String.red(): String {
    return "@|red $this|@".render()
}

fun String.yellow(): String {
    return "@|yellow $this|@".render()
}

fun String.render(): String {
    return Ansi.ansi().render(this).toString()
}
