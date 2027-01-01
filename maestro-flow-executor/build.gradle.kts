import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.detekt)
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    autoCorrect = true
    config.setFrom("${rootDir}/detekt.yml")
    source.setFrom("src/main/kotlin", "src/test/kotlin")
}

// device-core is not published publicly yet. It resolves from ~/.m2, and only when the build is given
// devicecore.init.gradle.kts. Its own POM brings drivers-core and the Android assembly at runtime.
val devicecoreVersion = "0.1.0-d341151e5199"

dependencies {
    // detekt.yml configures the formatting rule set, which detekt loads from this plugin.
    detektPlugins("io.gitlab.arturbosch.detekt:detekt-formatting:${libs.versions.detekt.get()}")

    // The contract's public types name the artifact manifest types, so whoever uses the contract needs them too.
    api(project(":maestro-utils"))

    // Maestro3FlowExecutor names device-core's Device type.
    api("dev.mobile.devicecore:implementation:$devicecoreVersion")
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.graaljs)
    implementation(libs.graaljsLanguage)
    implementation(libs.square.okhttp)
    implementation(libs.jackson.module.kotlin)
    implementation("org.snakeyaml:snakeyaml-engine:2.9")

    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.google.truth)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(kotlin("reflect"))
    testImplementation(libs.junit.platform.launcher)
    // The conformance suite reads manifest.json.
    testImplementation(libs.jackson.module.kotlin)
    testImplementation(libs.square.mock.server)
    testImplementation("com.google.jimfs:jimfs:1.3.0")
    testRuntimeOnly(libs.junit.jupiter.engine)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

tasks.named("compileKotlin", KotlinCompilationTask::class.java) {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjdk-release=17")
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    // The import rules test reads the source files, so a change to one must rerun the tests.
    inputs.dir("src/main").withPathSensitivity(PathSensitivity.RELATIVE)
}
