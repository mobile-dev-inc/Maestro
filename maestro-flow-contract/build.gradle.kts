import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
    alias(libs.plugins.detekt)
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    autoCorrect = true
    config.setFrom("${rootDir}/detekt.yml")
    source.setFrom("src/main/kotlin", "src/testFixtures/kotlin", "src/test/kotlin")
}

dependencies {
    // detekt.yml configures the formatting rule set, which detekt loads from this plugin.
    detektPlugins("io.gitlab.arturbosch.detekt:detekt-formatting:${libs.versions.detekt.get()}")

    testFixturesApi(libs.junit.jupiter.api)
    testFixturesApi(libs.kotlinx.coroutines.core)
    testFixturesImplementation(libs.google.truth)

    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.google.truth)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(kotlin("reflect"))
    testImplementation(libs.junit.platform.launcher)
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
}
