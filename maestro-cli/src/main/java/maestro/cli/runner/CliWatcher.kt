package maestro.cli.runner

import java.io.InputStream
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal object CliWatcher {

    /**
     * Waits for one of [files] to change, or for the user to press ENTER, and says which it was. Should
     * [failure] fail before either, this throws what it failed with.
     */
    fun waitForFileChangeOrEnter(fileWatcher: FileWatcher, files: List<Path>, failure: CompletableFuture<Nothing>? = null): SignalType {
        val executor = Executors.newCachedThreadPool()

        val fileChangeFuture = CompletableFuture.supplyAsync({
            fileWatcher.waitForChange(files)
            SignalType.FILE_CHANGE
        }, executor)

        val enterFuture = CompletableFuture.supplyAsync({
            interruptibleWaitForChar(System.`in`, '\n')
            SignalType.ENTER
        }, executor)

        try {
            return CompletableFuture.anyOf(*listOfNotNull(fileChangeFuture, enterFuture, failure).toTypedArray()).get() as SignalType
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            executor.shutdownNow()
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                throw InterruptedException("Timed out waiting for threads to shutdown")
            }
        }
    }

    private fun interruptibleWaitForChar(inputStream: InputStream, c: Char) {
        while (true) {
            if (inputStream.available() > 0) {
                if (inputStream.read().toChar() == c) {
                    return
                }
            } else {
                Thread.sleep(100)
            }
        }
    }

    enum class SignalType {
        ENTER, FILE_CHANGE
    }
}
