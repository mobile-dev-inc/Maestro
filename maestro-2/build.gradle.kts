import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import org.gradle.language.jvm.tasks.ProcessResources
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.util.Locale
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

// How the engine is started. The maestro client (`maestro-cli`) reads both from the manifest written by
// `engineManifest` below, so this is the one place they are set.
val engineMainClass = "maestro.cli.AppKt"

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
    implementation(libs.posthog)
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
    implementation(libs.square.okhttp)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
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
    implementation("org.jetbrains.kotlinx:kotlinx-io-core:0.2.0")
    implementation(libs.mcp.kotlin.sdk) {
        exclude(group = "org.slf4j", module = "slf4j-simple")
        exclude(group = "io.ktor")
    }
    implementation(libs.logging.sl4j)
    implementation(libs.logging.api)
    implementation(libs.logging.layout.template)
    implementation(libs.log4j.core)
    implementation(libs.mordant)

    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testImplementation(libs.mockk)
    testImplementation(libs.google.truth)
    testImplementation(libs.system.stubs.jupiter)
    testImplementation(libs.square.mock.server)
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}

val mcpViewerDir = layout.projectDirectory.dir("mcp-viewer")
val simulatorServerSha = libs.versions.simulatorServer.get()
val simulatorServerGeneratedDir = layout.buildDirectory.dir("generated/simulator-server")

val downloadSimulatorServer = tasks.register("downloadSimulatorServer") {
    val sha = simulatorServerSha
    val outDir = simulatorServerGeneratedDir.get().asFile
    inputs.property("sha", sha)
    outputs.dir(outDir)

    doLast {
        val tag = "simulator-server-$sha"
        val baseUrl = "https://github.com/mobile-dev-inc/simulator-server-releases/releases/download/$tag"
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

        fun download(assetName: String): ByteArray {
            val req = HttpRequest.newBuilder(URI.create("$baseUrl/$assetName"))
                .header("User-Agent", "maestro-cli-build")
                .GET()
                .build()
            val resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
            check(resp.statusCode() == 200) {
                "Failed to download $assetName from simulator-server-releases (HTTP ${resp.statusCode()}). " +
                    "Check that release $tag exists with the expected assets."
            }
            return resp.body()
        }

        val sums = String(download("SHA256SUMS"), Charsets.UTF_8)
            .lineSequence()
            .mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"), limit = 2)
                if (parts.size == 2 && parts[0].length == 64) parts[1] to parts[0].lowercase() else null
            }
            .toMap()

        val platforms = listOf(
            Triple("darwin", "simulator-server-$sha-darwin-universal.tar.gz", "targz"),
            Triple("linux", "simulator-server-$sha-linux-x86_64.tar.gz", "targz"),
            Triple("windows", "simulator-server-$sha-windows-x86_64.zip", "zip"),
        )

        outDir.deleteRecursively()
        val depsRoot = outDir.resolve("deps/simulator-server").apply { mkdirs() }

        platforms.forEach { (platform, assetName, kind) ->
            val expected = sums[assetName]
                ?: error("SHA256SUMS in release $tag has no entry for $assetName")
            val bytes = download(assetName)
            val actual = MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
            check(actual == expected) {
                "Checksum mismatch for $assetName: expected $expected, got $actual"
            }

            val archive = outDir.resolve(assetName).apply { parentFile.mkdirs() }
            archive.writeBytes(bytes)

            val platformDir = depsRoot.resolve(platform).apply { mkdirs() }
            copy {
                from(if (kind == "zip") zipTree(archive) else tarTree(resources.gzip(archive)))
                into(platformDir)
            }
            archive.delete()
        }

        outDir.resolve("simulator-server-version.txt").writeText(sha)
    }
}

val isWindows = System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")
val npmCommand = if (isWindows) "npm.cmd" else "npm"

tasks.register<Exec>("installMcpViewerDeps") {
    workingDir = mcpViewerDir.asFile
    inputs.file(mcpViewerDir.file("package.json"))
    inputs.file(mcpViewerDir.file("package-lock.json"))
        .optional()
        .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(mcpViewerDir.dir("node_modules"))
    commandLine(npmCommand, "install")
}

tasks.register<Exec>("buildMcpViewer") {
    workingDir = mcpViewerDir.asFile
    val inputFiles = fileTree(mcpViewerDir) {
        exclude("build", "node_modules")
    }
    inputs.files(inputFiles)
    outputs.file(mcpViewerDir.file("build/raw/index.html"))
    dependsOn("installMcpViewerDeps")
    commandLine(npmCommand, "run", "build")
}

tasks.named<ProcessResources>("processResources") {
    dependsOn("buildMcpViewer")
    dependsOn(downloadSimulatorServer)
    from(mcpViewerDir.dir("build/raw")) {
        into("mcp-viewer")
    }
    from(simulatorServerGeneratedDir) {
        into("")
    }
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
