package maestro.cli.command

/**
 * A command that an engine runs. Its class here says what the command is called, which options it takes and
 * what its help says, and nothing about what it does: the invocation goes to the engine as it was typed.
 *
 * The engine declares the command a second time, to read its arguments. `CommandDefinitionsTest`, here and in
 * the engine, holds both declarations to one description of the command, recorded in
 * `src/test/resources/commands/engine`.
 *
 * No engine has to run commands whole: each such command is marked with the engines that do, with
 * [maestro.cli.engine.EngineOnly].
 */
internal interface EngineCommand
