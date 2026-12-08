package maestro

/**
 * A key `pressKey` can press. [description] is the word written in YAML, matched case-insensitively by
 * [getByName]; the schema derived from the parser reads it through `@YamlValues(spelledBy = "description")`.
 *
 * The spelling deliberately does NOT live in a `@JsonProperty` on each constant. Jackson serializes this
 * enum as `PressKeyCommand.code` on the MaestroCommand wire, where the constant name is what is written
 * and read back, so renaming it there would break every command already persisted or in flight.
 */
enum class KeyCode(
    val description: String,
) {

    ENTER("Enter"),
    BACKSPACE("Backspace"),
    BACK("Back"),
    HOME("Home"),
    LOCK("Lock"),
    VOLUME_UP("Volume Up"),
    VOLUME_DOWN("Volume Down"),
    REMOTE_UP("Remote Dpad Up"),
    REMOTE_DOWN("Remote Dpad Down"),
    REMOTE_LEFT("Remote Dpad Left"),
    REMOTE_RIGHT("Remote Dpad Right"),
    REMOTE_CENTER("Remote Dpad Center"),
    REMOTE_PLAY_PAUSE("Remote Media Play Pause"),
    REMOTE_STOP("Remote Media Stop"),
    REMOTE_NEXT("Remote Media Next"),
    REMOTE_PREVIOUS("Remote Media Previous"),
    REMOTE_REWIND("Remote Media Rewind"),
    REMOTE_FAST_FORWARD("Remote Media Fast Forward"),
    ESCAPE("Escape"),
    POWER("Power"),
    TAB("Tab"),
    REMOTE_SYSTEM_NAVIGATION_UP("Remote System Navigation Up"),
    REMOTE_SYSTEM_NAVIGATION_DOWN("Remote System Navigation Down"),
    REMOTE_BUTTON_A("Remote Button A"),
    REMOTE_BUTTON_B("Remote Button B"),
    REMOTE_MENU("Remote Menu"),
    TV_INPUT("TV Input"),
    TV_INPUT_HDMI_1("TV Input HDMI 1"),
    TV_INPUT_HDMI_2("TV Input HDMI 2"),
    TV_INPUT_HDMI_3("TV Input HDMI 3"),
    REMOTE_PAGE_UP("Remote Page Up"),
    REMOTE_PAGE_DOWN("Remote Page Down"),
    REMOTE_GUIDE("Remote Guide"),
    REMOTE_TV_PROVIDER("Remote TV Provider"),
    REMOTE_ONE_TWO_THREE("Remote 123"),
    REMOTE_FOUR_COLORS("Remote Four Colors");

    companion object {
        fun getByName(name: String): KeyCode? {
            val lowercaseName = name.lowercase()
            return values().find { it.description.lowercase() == lowercaseName }
        }
    }

}
