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

dependencies {
    // detekt.yml configures the formatting rule set, which detekt loads from this plugin.
    detektPlugins("io.gitlab.arturbosch.detekt:detekt-formatting:${libs.versions.detekt.get()}")

    // The contract's public types name the artifact manifest types, so whoever uses the contract needs them too.
    api(project(":maestro-utils"))
    // Maestro2FlowExecutor's device type is maestro.Maestro, so whoever constructs it needs that class too.
    api(project(":maestro-client"))
    // Maestro2FlowExecutor's constructor takes the engine the AI commands ask, so whoever gives it one needs that type.
    api(project(":maestro-ai"))
    // The parser and Orchestra, which Maestro2FlowExecutor wraps. Nothing of theirs is in a public signature.
    implementation(project(":maestro-orchestra"))
    implementation(libs.kotlinx.coroutines.core)
    // The proxy for script requests is set on the OkHttp client Orchestra gives its script engine.
    implementation(libs.square.okhttp)
    // The executor reads back the manifest Orchestra wrote.
    implementation(libs.jackson.module.kotlin)

    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.google.truth)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(kotlin("reflect"))
    testImplementation(libs.junit.platform.launcher)
    // The conformance suite reads manifest.json.
    testImplementation(libs.jackson.module.kotlin)
    // FakeDriver, the in-process device the Maestro 2 executor's tests run against. It is in that module's main sources.
    testImplementation(project(":maestro-test"))
    // A local HTTP proxy, for the test of the script proxy option.
    testImplementation(libs.wiremock)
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
