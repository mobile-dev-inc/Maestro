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

    // The runner's public types name the contract's types, so whoever uses the runner needs them too.
    api(project(":maestro-flow-executor"))

    implementation(libs.kotlinx.coroutines.core)
    // FlowSuiteConfig.fromFile reads YAML, and so does the check that tells a config file from a flow.
    implementation(libs.jackson.dataformat.yaml)
    // fromFile binds a config file's keys with the Kotlin module, as the reader of WorkspaceConfig does.
    implementation(libs.jackson.module.kotlin)
    implementation(libs.slf4j.api)

    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.google.truth)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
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
