package maestro.engine.util

import java.io.IOException

object IOSEnvUtils {

    val xcodeVersion: String?
        get() {
            val lines = try {
                runProcess("xcodebuild", "-version")
            } catch (e: IOException) {
                // Xcode toolchain is probably not installed
                return null
            }

            if (lines.size == 2 && lines.first().contains(' ')) {
                // Correct xcodebuild invocation is always 2 lines. Example:
                //   $ xcodebuild -version
                //   Xcode 15.4
                //   Build version 15F31d
                return lines.first().split(' ')[1]
            }

            return null
        }
}
