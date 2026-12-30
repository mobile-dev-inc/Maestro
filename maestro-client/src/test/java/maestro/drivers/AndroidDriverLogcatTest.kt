package maestro.drivers

import com.google.common.truth.Truth.assertThat
import dadb.AdbShellResponse
import maestro.android.AndroidDeviceConnection
import maestro.android.FakeDadb
import maestro.android.InterruptProofLatch
import maestro.device.DeviceArtifactFiles
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AndroidDriverLogcatTest {
    @Test
    fun `a stalled logcat cannot hold up teardown or write late files`(@TempDir outputDir: File) {
        val release = InterruptProofLatch()
        val started = CountDownLatch(3)
        val finished = CountDownLatch(3)
        val adb = FakeDadb(onShell = {
            started.countDown()
            release.awaitUninterruptibly()
            finished.countDown()
            AdbShellResponse("late", "", 0)
        })
        val driver = AndroidDriver(AndroidDeviceConnection.forTest(adb), reinstallDriver = false, logcatReadTimeoutMs = 100)
        val caller = Executors.newSingleThreadExecutor()
        try {
            val result = caller.submit(Callable {
                driver.stopAndCollectDeviceLogs(outputDir) +
                    driver.collectCrashArtifacts("example.app", 0L, outputDir)
            })
            assertThat(result.get(5, TimeUnit.SECONDS)).isEmpty()
            assertThat(started.count).isEqualTo(0)
            release.release()
            assertThat(finished.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(outputDir.listFiles()).isEmpty()
        } finally {
            release.release()
            caller.shutdownNow()
            driver.close()
        }
    }

    @Test
    fun `a responsive logcat still produces the device log`(@TempDir outputDir: File) {
        val adb = FakeDadb(onShell = { AdbShellResponse("captured log\n", "", 0) })
        val driver = AndroidDriver(AndroidDeviceConnection.forTest(adb), reinstallDriver = false)
        try {
            val log = driver.stopAndCollectDeviceLogs(outputDir).single()
            assertThat(log.file).isEqualTo(File(outputDir, DeviceArtifactFiles.LOGCAT))
            assertThat(log.file.readText()).isEqualTo("captured log\n")
        } finally {
            driver.close()
        }
    }
}
