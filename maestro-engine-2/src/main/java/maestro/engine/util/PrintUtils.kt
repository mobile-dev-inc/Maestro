package maestro.engine.util

import org.jline.jansi.Ansi

/** What the engine says to the person at the terminal, which reaches them by the client's stderr. */
object PrintUtils {

    fun message(message: String) {
        println(Ansi.ansi().render("@|cyan \n$message|@"))
    }

}
