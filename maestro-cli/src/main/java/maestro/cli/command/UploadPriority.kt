package maestro.cli.command

/** Queue priority of an upload within its org. Maestro Cloud defaults to [NORMAL] when none is sent. */
enum class UploadPriority {
    LOW,
    NORMAL,
    HIGH;

    /** How Maestro Cloud expects the value: "low", "normal", "high". */
    val apiName: String get() = name.lowercase()

    companion object {
        /** Case-insensitive match on the name; null when unknown. */
        fun fromApiName(value: String): UploadPriority? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }

        /** Accepted values for help and error text: "low, normal, high". */
        val apiNames: String get() = entries.joinToString { it.apiName }
    }
}
