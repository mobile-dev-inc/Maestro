package maestro.flowexecutor.maestro3.behavior

import kotlinx.coroutines.awaitCancellation
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.utils.artifacts.ArtifactManifest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/*
 * Ports a teardown case puts over the real ones, with `execute(flow, ports = { it.copy(scripts = ...) })`.
 * Each does what the real port does, except for the one call the case is about.
 */

/** The script engine it is given, counting how many times it was closed. */
internal class CountingScripts(private val real: Scripts) : Scripts by real {
    private val closed = AtomicInteger()

    /** How many times `close()` was called. */
    val closes: Int
        get() = closed.get()

    override fun close() {
        closed.incrementAndGet()
        real.close()
    }
}

/**
 * The script engine it is given, with a `close()` that never returns by itself. It waits on a latch nobody
 * counts down, so an interrupt ends it and nothing else does: that is what a cap can cut off.
 */
internal class ScriptsWhoseCloseHangs(real: Scripts) : Scripts by real {
    private val called = AtomicInteger()

    /** How many times `close()` was called. */
    val closes: Int
        get() = called.get()

    override fun close() {
        called.incrementAndGet()
        CountDownLatch(1).await()
    }
}

/** The artifact sink it is given, with a `finish()` that waits until it is cancelled. */
internal class ArtifactsWhoseFinishHangs(real: ArtifactSink) : ArtifactSink by real {
    private val called = AtomicInteger()

    /** How many times `finish()` was called. */
    val finishes: Int
        get() = called.get()

    override suspend fun finish(): ArtifactManifest {
        called.incrementAndGet()
        awaitCancellation()
    }
}
