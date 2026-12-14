package maestro.cli.util

import org.jline.jansi.Ansi

object PrintUtils {

    fun info(message: String, bold: Boolean = false, newline: Boolean = true) {
        val function: (Any) -> Unit = if (newline) ::println else ::print
        function(
            Ansi.ansi()
                .bold(apply = bold)
                .render(message)
                .boldOff()
        )
    }

    fun message(message: String) {
        println(Ansi.ansi().render("@|cyan \n$message|@"))
    }

    fun success(message: String, bold: Boolean = false) {
        println(
            Ansi.ansi()
                .render("\n")
                .fgBrightGreen()
                .bold(apply = bold)
                .render(message)
                .boldOff()
                .fgDefault()
        )
    }

    fun err(message: String, bold: Boolean = false) {
        println(
            Ansi.ansi()
                .render("\n")
                .fgRed()
                .bold(apply = bold)
                .render(message)
                .boldOff()
                .fgDefault()
        )
    }

    fun warn(message: String, bold: Boolean = false) {
        println(
            Ansi.ansi()
                .render("\n")
                .fgYellow()
                .bold(apply = bold)
                .render(message)
                .boldOff()
                .fgDefault()
        )
    }

    fun Ansi.bold(apply: Boolean = true): Ansi {
        return if (apply) {
            bold()
        } else {
            this
        }
    }

}
