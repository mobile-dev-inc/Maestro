package maestro.cli.view

import org.jline.jansi.Ansi

fun String.magenta(): String {
    return "@|magenta $this|@".render()
}

fun String.red(): String {
    return "@|red $this|@".render()
}

fun String.brightRed(): String {
    return "\u001B[91m$this\u001B[0m"
}

fun String.green(): String {
    return "@|green $this|@".render()
}

fun String.blue(): String {
    return "@|blue $this|@".render()
}

fun String.bold(): String {
    return "@|bold $this|@".render()
}

fun String.yellow(): String {
    return "@|yellow $this|@".render()
}

fun String.cyan(): String {
    return "@|cyan $this|@".render()
}

fun String.faint(): String {
    return "@|faint $this|@".render()
}

fun String.render(): String {
    return Ansi.ansi().render(this).toString()
}
