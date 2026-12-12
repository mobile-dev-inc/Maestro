package maestro.cli.command

import picocli.CommandLine

/**
 * One command as its users and its parser see it: the help it prints, then every option and parameter it
 * takes, the hidden ones too.
 *
 * This is a copy of the function the maestro client's tests record its commands with (`maestro-cli`, same
 * file). `CommandDefinitionsTest` describes this engine's declaration of a command with it, and must come to
 * what the client recorded.
 */
internal fun describeCommand(command: CommandLine): String = buildString {
    val spec = command.commandSpec
    append(command.getUsageMessage(CommandLine.Help.Ansi.OFF).replace("\r\n", "\n"))
    append("---\n")
    append("command " + spec.name() + (if (spec.usageMessage().hidden()) "  hidden" else "") + "\n")
    for (option in spec.options().sortedBy { it.longestName() }) {
        val names = option.names().sortedBy { it.length }.joinToString(", ")
        append("option " + describeArg(names, option, option.negatable(), option.usageHelp(), option.versionHelp(), option.fallbackValue()) + "\n")
    }
    for (parameter in spec.positionalParameters().sortedBy { it.index().min() }) {
        append("parameter " + describeArg(parameter.paramLabel() + " at " + parameter.index(), parameter) + "\n")
    }
    for (name in spec.subcommands().keys.sorted()) append("subcommand $name\n")
}

private fun describeArg(
    name: String,
    arg: CommandLine.Model.ArgSpec,
    negatable: Boolean = false,
    usageHelp: Boolean = false,
    versionHelp: Boolean = false,
    fallback: String? = null,
): String {
    val types = listOf(arg.type()) + arg.auxiliaryTypes()
    val values = types.firstNotNullOfOrNull { it.enumConstants }
    return listOfNotNull(
        name,
        "arity=" + arg.arity(),
        "type=" + types.map { it.simpleName }.distinct().joinToString("/"),
        // What each value is called in the code, and what it is called on the command line.
        values?.let { "values=" + it.joinToString(",") { value -> (value as Enum<*>).name + "(" + value + ")" } },
        if (arg.required()) "required" else null,
        if (negatable) "negatable" else null,
        if (usageHelp) "help" else null,
        if (versionHelp) "version" else null,
        if (arg.hidden()) "hidden" else null,
        arg.splitRegex()?.takeIf { it.isNotEmpty() }?.let { "split=$it" },
        arg.defaultValue()?.let { "default=$it" },
        fallback?.takeIf { it.isNotEmpty() }?.let { "fallback=$it" },
        if (arg.converters().isNotEmpty()) "converter" else null,
    ).joinToString("  ")
}
