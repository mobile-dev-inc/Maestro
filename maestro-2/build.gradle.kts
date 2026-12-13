import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import java.util.Properties

@Suppress("DSL_SCOPE_VIOLATION")
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

group = "dev.mobile"

// Maestro is released as one distribution with one version, kept by the module that releases it.
val CLI_VERSION: String = Properties()
    .apply { rootProject.file("maestro-cli/gradle.properties").inputStream().use(::load) }
    .getProperty("CLI_VERSION")

version = CLI_VERSION

// How the engine is started. The maestro client (`maestro-cli`) reads these from the manifest written by
// `engineManifest` below, so this is the one place they are set.
val engineMainClass = "maestro.cli.AppKt"

// Serves the engine API, which the client uses for the commands it runs itself. See maestro.cli.engineapi.
val engineApiMainClass = "maestro.cli.engineapi.EngineApiKt"

// Suppresses the Java 24+ "restricted method" warning that Jansi/jline trip when loading their native
// library. Anyone launching the jars with `java` directly will still see the warning on Java 24+ unless
// they pass --enable-native-access=ALL-UNNAMED themselves; behaviour is otherwise unaffected.
val engineJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")

tasks.named<Jar>("jar") {
    manifest {
        attributes["Main-Class"] = engineMainClass
    }
    // Include the driver source directly
    from("../maestro-ios-xctest-runner") {
        into("driver/ios")
        include(
            "maestro-driver-ios/**",
            "maestro-driver-iosUITests/**",
            "maestro-driver-ios.xcodeproj/**",
        )
    }
}

tasks.register<JavaExec>("run") {
    group = "application"
    description = "Runs the Maestro 2 engine on its own, without the maestro client in front of it."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set(engineMainClass)
    jvmArgs(engineJvmArgs)
    standardInput = System.`in`
    workingDir = rootDir
}

dependencies {
    implementation(project(path = ":maestro-utils"))
    annotationProcessor(libs.picocli.codegen)

    implementation(project(":maestro-orchestra"))
    implementation(project(":maestro-client"))
    implementation(project(":maestro-ios"))
    implementation(project(":maestro-ios-driver"))
    implementation(libs.apk.parser)
    implementation(libs.dd.plist)
    implementation(libs.dadb)
    implementation(libs.picocli)
    implementation(libs.jackson.core.databind)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.jackson.dataformat.yaml)
    implementation(libs.jackson.dataformat.xml)
    implementation(libs.jackson.datatype.jsr310)
    implementation(libs.jansi)
    implementation(libs.jansinative)
    implementation(libs.jcodec)
    implementation(libs.jcodec.awt)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(platform(libs.netty.bom))
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.compress4j)
    implementation(libs.commons.codec)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.html)
    implementation(libs.skiko.macos.arm64)
    implementation(libs.skiko.macos.x64)
    implementation(libs.skiko.linux.arm64)
    implementation(libs.skiko.linux.x64)
    implementation(libs.skiko.windows.arm64)
    implementation(libs.skiko.windows.x64)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.logging.sl4j)
    implementation(libs.logging.api)
    implementation(libs.logging.layout.template)
    implementation(libs.log4j.core)
    constraints {
        // appdirs, which the drivers use, asks for a JNA from before Windows on ARM. Nothing else here raises it.
        implementation("net.java.dev.jna:jna:5.14.0")

        // The engine used to share a classpath with the MCP server, whose SDK asks for newer versions of these
        // than the modules the engine is made of. It keeps the versions it has been released with.
        implementation("org.jetbrains.kotlin:kotlin-stdlib:2.3.10")
        implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.1.21")
        implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.1.21")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-jdk8:1.10.2")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j:1.10.2")
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.10.0")
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    }

    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testImplementation(libs.mockk)
    testImplementation(libs.google.truth)
    testImplementation(libs.system.stubs.jupiter)
    // A device that is not there, to run flows on.
    testImplementation(project(":maestro-test"))
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

tasks.named("compileKotlin", KotlinCompilationTask::class.java) {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjdk-release=17")
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    environment("MAESTRO_CLI_NO_ANALYTICS", "1")

    // The commands as the client defines them, which CommandDefinitionsTest holds this engine's own to.
    val commandDefinitions = rootProject.layout.projectDirectory.dir("maestro-cli/src/test/resources/commands")
    inputs.dir(commandDefinitions).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("maestro.commandDefinitions", commandDefinitions.asFile.path)
}

tasks.create("createProperties") {
    dependsOn("processResources")

    doLast {
        File("$buildDir/resources/main/version.properties").writer().use { w ->
            val p = Properties()
            p["version"] = CLI_VERSION
            p.store(w, null)
        }
    }
}

tasks.register<Copy>("createTestResources") {
    from("../maestro-ios-xctest-runner") {
        into("driver/ios")
        include(
            "maestro-driver-ios/**",
            "maestro-driver-iosUITests/**",
            "maestro-driver-ios.xcodeproj/**"
        )
    }
    into(layout.buildDirectory.dir("resources/test"))
}

tasks.named("classes") {
    dependsOn("createTestResources")
    dependsOn("createProperties")
}

val engineManifest = tasks.register<WriteProperties>("engineManifest") {
    destinationFile.set(layout.buildDirectory.file("engine-manifest/engine.properties"))
    property("main-class", engineMainClass)
    property("api-main-class", engineApiMainClass)
    property("jvm-args", engineJvmArgs.joinToString(" "))
}

// The engine as it is installed: every jar of its classpath in one directory, with the manifest that says
// how to start it. `maestro-cli` ships this directory as lib/maestro-2 of the distribution.
val engineDir = tasks.register<Sync>("engineDir") {
    from(tasks.named<Jar>("jar"))
    from(configurations.runtimeClasspath)
    from(engineManifest)
    into(layout.buildDirectory.dir("engine"))
}

val engine by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}

artifacts {
    add(engine.name, layout.buildDirectory.dir("engine")) {
        builtBy(engineDir)
    }
}
