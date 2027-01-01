// Local only. Lets this build find device-core in ~/.m2: pass it with -I, or copy it to ~/.gradle/init.d/.
// Public CI does not pass it, so CI cannot resolve device-core until it is published publicly.
settingsEvaluated {
    dependencyResolutionManagement.repositories.mavenLocal {
        content { includeGroup("dev.mobile.devicecore") }
    }
}
