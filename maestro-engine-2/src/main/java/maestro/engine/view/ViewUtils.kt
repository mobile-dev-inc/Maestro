package maestro.engine.view

import org.jline.jansi.Ansi

fun String.yellow(): String {
    return "@|yellow $this|@".render()
}

fun String.render(): String {
    return Ansi.ansi().render(this).toString()
}
