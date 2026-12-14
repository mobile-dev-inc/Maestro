package maestro.cli.engine

/** What flows are given besides what the user names for them. */
internal object FlowEnv {

    /** Names that whoever runs a flow sets for it, and that nothing else may. */
    private val SET_BY_THE_RUN = setOf("MAESTRO_SHARD_ID", "MAESTRO_SHARD_INDEX")

    /**
     * [env] with the `MAESTRO_` variables of the environment the command runs in, [shell], where [env] does
     * not set them itself. It is how a flow reads what a CI job or a shell profile sets, without the user
     * naming each one.
     */
    fun withShell(env: Map<String, String>, shell: Map<String, String> = System.getenv()): Map<String, String> =
        env + shell.filter { (name, value) ->
            name.startsWith("MAESTRO_") && name !in env && name !in SET_BY_THE_RUN && value.isNotEmpty()
        }

    /**
     * [env] for a flow of a run that is spread over devices, on the device [shardIndex], counted from 0, or of
     * a run on one device when it is null. A flow reads which device it is on from `MAESTRO_SHARD_INDEX`, and
     * from `MAESTRO_SHARD_ID`, which counts from 1. Whatever [env] says of them is not kept.
     */
    fun forShard(env: Map<String, String>, shardIndex: Int?): Map<String, String> {
        val index = shardIndex ?: 0
        return env + mapOf("MAESTRO_SHARD_ID" to (index + 1).toString(), "MAESTRO_SHARD_INDEX" to index.toString())
    }
}
