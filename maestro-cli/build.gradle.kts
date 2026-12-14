import org.jreleaser.model.Active.ALWAYS
import org.gradle.language.jvm.tasks.ProcessResources
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import org.jreleaser.model.Stereotype
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.util.Locale

@Suppress("DSL_SCOPE_VIOLATION")
plugins {
    application
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.jreleaser)
}

group = "dev.mobile"

val CLI_VERSION: String by project

application {
    applicationName = "maestro"
    mainClass.set("maestro.cli.MainKt")
    // Suppresses the Java 24+ "restricted method" warning that Jansi/jline trip when loading their native
    // library, which the client does to find out whether it is writing to a terminal.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

// The Maestro 2 engine: its jars and the manifest that says how to start it, built by `maestro-engine-2`. The
// client does not link against it. It ships the directory and starts the engine as a JVM of its own.
val engine2 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

// What the client's own commands need, and what it does around every command: analytics, and the check for
// a newer Maestro. There is no engine code here: for work on devices the client asks an engine, through its API.
dependencies {
    engine2(project(path = ":maestro-engine-2", configuration = "engine"))

    implementation(project(":maestro-utils"))
    annotationProcessor(libs.picocli.codegen)
    implementation(libs.picocli)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation("org.jetbrains.kotlinx:kotlinx-io-core:0.2.0")
    implementation(libs.mcp.kotlin.sdk) {
        exclude(group = "org.slf4j", module = "slf4j-simple")
        exclude(group = "io.ktor")
    }
    implementation(libs.jackson.module.kotlin)
    // Reads which version of Maestro a workspace's config.yaml declares, which decides the engine.
    implementation(libs.jackson.dataformat.yaml)
    implementation(libs.jackson.dataformat.xml)
    implementation(libs.jackson.datatype.jsr310)
    implementation(libs.posthog)
    implementation(libs.jansi)
    implementation(libs.jansinative)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(platform(libs.netty.bom))
    implementation(libs.square.okhttp)
    implementation(libs.commons.codec)
    implementation(libs.compress4j)
    implementation(libs.apk.parser)
    implementation(libs.dd.plist)
    implementation(libs.appdirs)
    implementation(libs.kotlinx.html)
    implementation(libs.mordant)
    implementation(libs.image.comparison)
    // What `maestro record` makes its video with.
    implementation(libs.jcodec)
    implementation(libs.jcodec.awt)
    implementation(libs.skiko.macos.arm64)
    implementation(libs.skiko.macos.x64)
    implementation(libs.skiko.linux.arm64)
    implementation(libs.skiko.linux.x64)
    implementation(libs.skiko.windows.arm64)
    implementation(libs.skiko.windows.x64)
    // The MCP SDK and Ktor log through SLF4J. Nothing they log is for the MCP client to read.
    runtimeOnly(libs.slf4j.nop)
    constraints {
        // The client used to share a classpath with the engine, whose libraries ask for newer versions of these
        // than the client's own do. It keeps the versions it has been released with.
        implementation("org.jetbrains.kotlin:kotlin-reflect:1.9.20")
        implementation("com.google.code.gson:gson:2.13.2")
        implementation("org.jetbrains:annotations:26.1.0")
    }

    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testImplementation(libs.google.truth)
    testImplementation(libs.mockk)
    testImplementation(libs.square.mock.server)
}

// What `maestro --version` prints: the version of this distribution.
val versionProperties by tasks.registering {
    val version = CLI_VERSION
    val dir = layout.buildDirectory.dir("generated/version")
    inputs.property("version", version)
    outputs.dir(dir)
    doLast {
        dir.get().file("version.properties").asFile.writeText("version=$version\n")
    }
}

sourceSets {
    main {
        resources.srcDir(versionProperties)
    }
}

distributions {
    main {
        contents {
            into("lib/maestro-engine-2") {
                from(engine2)
            }
        }
    }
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

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
    workingDir = rootDir
    // Run from the build tree, the client has no installation to find the engine in.
    inputs.files(engine2)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dmaestro.engine2.dir=${engine2.singleFile}") })
}

/** The source that was used to create JvmVersion is here. It was compiled with JDK 1.1
 * on a Windows 32 bit machine using https://www.oracle.com/java/technologies/java-archive-downloads-javase11-downloads.html
 * with a META-INF/MANIFEST.MF of Main-Class: JvmVersion for the jvm-version.jar
 *
 * import java.util.StringTokenizer;
 *
 * class JvmVersion {
 *     public static void main(String[] args) {
 *         try {
 *             String javaVersion = System.getProperty("java.version");
 * 			StringTokenizer tokenizer = new StringTokenizer(javaVersion, ".");
 * 			String[] split = new String[tokenizer.countTokens()];
 * 			int count = 0;
 * 			while (tokenizer.hasMoreTokens()) {
 * 				split[count] = tokenizer.nextToken();
 * 				count++;
 * 			}
 *             if (javaVersion.startsWith("1.")) {
 *                 String version = split[1];
 *                 if (Integer.parseInt(version) >= 1 && Integer.parseInt(version) <= 8) {
 *                     System.out.println(version);
 *                     System.exit(0);
 *                 } else {
 * 					String base = "Expected a JVM version of 1.0 through to 1.8 for legacy JVM versioning. Instead got ";
 *                     String output = base.concat(version);
 *                     System.out.println(output);
 *                     System.exit(1);
 *                 }
 *             } else {
 *                 String version = split[0];
 *                 if (Integer.parseInt(version) >= 9) {
 *                     System.out.println(version);
 *                     System.exit(0);
 *                 } else {
 * 					String base = "Expected a JVM version of 9 or greater for new JVM versioning. Instead got ";
 * 					String output = base.concat(version);
 * 					System.out.println(output);
 *                     System.exit(1);
 *                 }
 *             }
 *         } catch (Exception e) {
 *             System.err.println(e.getMessage());
 *             System.exit(1);
 *         }
 *     }
 * }
 *
 */

fun windowsMinimumJavaText(minimumJavaVersion: String): String = """
set JAVA_VERSION=0
for /f "tokens=*" %%g in ('cmd /c ""%JAVA_EXE%" -classpath "%APP_HOME%\bin\*" JvmVersion"') do (
  set JAVA_VERSION=%%g
)

if %JAVA_VERSION% LSS $minimumJavaVersion (
  echo.
  echo ERROR: Java $minimumJavaVersion or higher is required.
  echo.
  echo Please update Java, then try again.
  echo To check your Java version, run: java -version
  echo.
  echo See https://maestro.dev/blog/introducing-maestro-2-0-0 for more details.
  goto fail
)
""".trimIndent().replace("\n", "\r\n")

fun unixMinimumJavaText(minimumJavaVersion: String): String = """
JAVA_VERSION=$( "${'$'}JAVACMD" -classpath "${'$'}APP_HOME"/bin/*.jar JvmVersion )
if [ "${'$'}JAVA_VERSION" -lt $minimumJavaVersion ]; then
  die "ERROR: Java $minimumJavaVersion or higher is required.

Please update Java, then try again.
To check your Java version, run: java -version

See https://maestro.dev/blog/introducing-maestro-2-0-0 for more details."
fi
""".trimIndent()

/** Replaces each of [edits] once, and fails the build if a Gradle upgrade has changed the text it expects. */
fun File.edit(vararg edits: Pair<String, String>) {
    writeText(edits.fold(readText()) { script, (old, new) ->
        check(old in script) { "$name: the generated start script no longer contains: $old" }
        script.replaceFirst(old, new)
    })
}

tasks.named<CreateStartScripts>("startScripts") {
    doNotTrackState("classpath uses a JVM wildcard glob that cannot be statted on Windows")
    classpath = files("${layout.buildDirectory.get().asFile}/libs/*")
    doLast {
        val minimumJavaVersion = "17"
        val unixExec = "exec \"\$JAVACMD\" \"$@\""
        val windowsExec = "@rem Execute maestro"

        // JAVA_OPTS and MAESTRO_OPTS are for the engine. The client reads them and passes them on, and sets
        // the system properties among them for itself (see JvmOptions.kt); applied whole to the client as
        // well, a debugger port would be taken before the engine asks for it.
        unixScript.edit(
            "\"\$DEFAULT_JVM_OPTS \$JAVA_OPTS \$MAESTRO_OPTS\"" to "\"\$DEFAULT_JVM_OPTS\"",
            unixExec to unixMinimumJavaText(minimumJavaVersion) + "\n\n" + unixExec,
        )
        windowsScript.edit(
            "%DEFAULT_JVM_OPTS% %JAVA_OPTS% %MAESTRO_OPTS%" to "%DEFAULT_JVM_OPTS%",
            windowsExec to windowsMinimumJavaText(minimumJavaVersion) + "\r\n\r\n" + windowsExec,
        )

        val path = project.projectDir.toPath().resolve("jvm-version.jar")

        copy {
            from(path)
            into(outputDir)
        }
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
    // No test sends analytics from the machine it runs on. One that checks what is sent starts a client of
    // its own, without this, and points it at a stand-in.
    environment("MAESTRO_CLI_NO_ANALYTICS", "1")
    // The engine this build ships, for the tests that run the client in front of it.
    inputs.files(engine2)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dmaestro.engine2.dir=${engine2.singleFile}") })
    // EngineConformanceTest checks more, or another engine, when it is asked to from outside: see there.
    outputs.upToDateWhen { System.getenv().keys.none { it.startsWith("MAESTRO_CONFORMANCE_") } }
}

tasks.named<Zip>("distZip") {
    archiveFileName.set("maestro.zip")
}

tasks.named<Tar>("distTar") {
    archiveFileName.set("maestro.tar")
}

jreleaser {
    version = CLI_VERSION
    gitRootSearch.set(true)

    project {
        name.set("Maestro CLI")
        description.set("The easiest way to automate UI testing for your mobile app")
        links {
            homepage.set("https://maestro.mobile.dev")
            bugTracker.set("https://github.com/mobile-dev-inc/maestro/issues")
        }
        authors.set(listOf("Dmitry Zaytsev", "Amanjeet Singh", "Leland Takamine", "Arthur Saveliev", "Axel Niklasson", "Berik Visschers"))
        license.set("Apache-2.0")
        copyright.set("mobile.dev 2024")
    }

    distributions {
        create("maestro") {
            stereotype.set(Stereotype.CLI)

            executable {
                name.set("maestro")
            }

            artifact {
                setPath("build/distributions/maestro.zip")
            }

            release {
                github {
                    repoOwner.set("mobile-dev-inc")
                    name.set("maestro")
                    tagName.set("cli-$CLI_VERSION")
                    releaseName.set("CLI $CLI_VERSION")
                    overwrite.set(true)

                    changelog {
                        // GitHub removes dots Markdown headers (1.37.5 becomes 1375)
                        extraProperties.put("versionHeader", CLI_VERSION.replace(".", ""))

                        formatted.set(ALWAYS)
                        content.set("""
                            [See changelog in the CHANGELOG.md file][link]

                            [link]: https://github.com/mobile-dev-inc/maestro/blob/main/CHANGELOG.md#{{changelogVersionHeader}}
                        """.trimIndent()
                        )
                    }
                }
            }
        }
    }

    packagers {
        brew {
            setActive("RELEASE")
            extraProperties.put("skipJava", "true")
            formulaName.set("Maestro")

            // The default template path
            templateDirectory.set(file("src/jreleaser/distributions/maestro/brew"))

            repoTap {
                repoOwner.set("mobile-dev-inc")
                name.set("homebrew-tap")
            }

            dependencies {
                dependency("openjdk", "17+")
            }
        }
    }
}
