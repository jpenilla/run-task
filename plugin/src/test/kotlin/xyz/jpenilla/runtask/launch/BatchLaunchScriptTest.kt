/*
 * Run Task Gradle Plugins
 * Copyright (c) 2024 Jason Penilla
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package xyz.jpenilla.runtask.launch

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import xyz.jpenilla.runtask.task.GenerateLaunchScript
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.system.exitProcess

/**
 * Runs generated batch files with random values, and checks that java receives them unchanged.
 *
 * Set `RUN_TASK_FUZZ_CASES` and `RUN_TASK_FUZZ_SEED` to run more, or other, cases.
 */
class BatchLaunchScriptTest {
  private val nameChars = "abAB01 &!^%()[]{}'`~@#\$+=,;-_.üé"

  // Quotes in arguments typed by the user aren't included, since cmd and java disagree about escaping them
  private val typedChars = "$nameChars<>|:*?/\\"
  private val anyChars = "$typedChars\"\t"

  @Test
  fun passesRandomValuesThrough(@TempDir temp: Path) {
    assumeTrue(System.getProperty("os.name").startsWith("Windows"))
    val cases = System.getenv("RUN_TASK_FUZZ_CASES")?.toInt() ?: 24
    val seed = System.getenv("RUN_TASK_FUZZ_SEED")?.toInt() ?: 1
    val executor = Executors.newFixedThreadPool(4)
    try {
      val failures = (seed until seed + cases)
        .map { caseSeed -> executor.submit<String?> { runCatching { runCase(temp.resolve("c$caseSeed"), Random(caseSeed)) }.exceptionOrNull()?.let { "seed $caseSeed: $it" } } }
        .mapNotNull { it.get() }
      assertTrue(failures.isEmpty()) { "${failures.size} of $cases failed\n" + failures.joinToString("\n\n") }
    } finally {
      executor.shutdownNow()
    }
  }

  private fun Random.string(chars: String, max: Int, min: Int = 0): String = String(CharArray(nextInt(min, max + 1)) { chars[nextInt(chars.length)] })

  // cmd can't run any batch file in some directories with repeated semicolons
  private fun Random.directoryName(): String = "d" + string(nameChars, 10).replace(Regex(";+"), ";") + "z"

  private fun runCase(temp: Path, random: Random) {
    val root = temp.resolve(random.directoryName())
    val projectDir = if (random.nextBoolean()) root.resolve(random.directoryName()) else root
    val runDir = projectDir.resolve(random.directoryName()).createDirectories()
    val project = ProjectBuilder.builder().withProjectDir(projectDir.toFile()).withGradleUserHomeDir(temp.resolve("home").toFile()).build()
    val task = project.tasks.register("generate", GenerateLaunchScript::class.java).get()
    task.runTask.set("runServer")
    task.projectPath.set(":")
    task.projectDirectory.set(projectDir.toFile())
    task.buildDirectory.set(projectDir.resolve("build").toFile())
    task.rootDirectory.set(root.toFile())
    task.runTaskNames.set(setOf("runServer"))
    if (random.nextBoolean()) task.scriptDirectory.set(random.directoryName())
    root.resolve("gradlew").writeText("")
    // Stands in for Gradle: records its arguments, and completes the launch files, which are already there
    val exportDir = projectDir.resolve("build/run-task/launch/runServer")
    val gradleOut = temp.resolve("gradle.txt")
    root.resolve("gradlew.bat").writeText(
      "@echo off\r\nsetlocal DisableDelayedExpansion\r\n\"%FUZZ_JAVA%\" -XX:TieredStopAtLevel=1 -cp \"%FUZZ_CP%\" ${Print::class.java.name} \"%FUZZ_GRADLE_OUT%\" 0 %*\r\n" +
        "<nul set /p \"=$LAUNCH_FORMAT\" >\"%FUZZ_EXPORT%\\${LaunchFiles.FORMAT}\"\r\n\"%COMSPEC%\" /c exit 0\r\n"
    )
    task.generate()
    val script = projectDir.resolve(task.scriptDirectory.getOrElse(".")).resolve("runServer.bat").normalize()

    val set = (0 until random.nextInt(4)).associate {
      "FUZZ_SET_$it" + random.string("().-x ", 3) + "x" to random.string(if (random.nextBoolean()) anyChars else "$anyChars\n\r日本語", 40, 1)
    }
    val exitCode = random.nextInt(0, 100)
    val jvmArgs = (0 until random.nextInt(3)).map { "-Dtask.$it=" + random.string(anyChars, 20) }
    val taskArgs = (0 until random.nextInt(4)).map { random.string(anyChars, 20) }
    val java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString()
    val out = temp.resolve("out.txt")
    LaunchFiles.write(
      exportDir,
      LaunchSpec(
        task = ":runServer",
        workingDirectory = runDir.toString(),
        environment = LaunchSpec.Environment(set, listOf("FUZZ_UNSET")),
        javaExecutable = java,
        javaVersion = 17,
        jvmArgs = listOf("-XX:TieredStopAtLevel=1") + jvmArgs,
        mainArgs = listOf("-cp", System.getProperty("java.class.path"), Print::class.java.name, out.toString(), exitCode.toString()) + taskArgs,
      ),
      windows = true,
    )

    // java expands wildcards in arguments from the command line, like for any other program
    val userArgs = (0 until random.nextInt(4)).map { random.string(typedChars.filterNot { it in "*?" }, 20) }
    val extraJvmArgs = (0 until random.nextInt(3)).map { "-Dextra.$it=" + random.string(typedChars.filterNot { it in "*?" }, 20) }
    val noBuild = random.nextBoolean()
    val command = "\"" + quote(script.toString()) + (if (noBuild) " --no-build" else "") + " -- " + userArgs.joinToString(" ", transform = ::quote) + "\""
    val console = temp.resolve("console.txt")
    val process = ProcessBuilder("cmd.exe", "/d", "/s", "/c", command).directory(temp.toFile()).redirectErrorStream(true).redirectOutput(console.toFile()).apply {
      environment()["RUN_TASK_JVM_ARGS"] = extraJvmArgs.joinToString(" ", transform = ::quote)
      environment()["FUZZ_UNSET"] = "x"
      environment()["FUZZ_JAVA"] = java
      environment()["FUZZ_CP"] = System.getProperty("java.class.path")
      environment()["FUZZ_GRADLE_OUT"] = gradleOut.toString()
      environment()["FUZZ_EXPORT"] = exportDir.toString()
    }.start()
    process.outputStream.close()
    if (!process.waitFor(60, TimeUnit.SECONDS)) {
      process.descendants().forEach { it.destroyForcibly() }
      process.destroyForcibly()
      error("Timed out: $command\n${console.readText()}")
    }
    val context = "command: $command\nscript output: " + console.toFile().readText(Charsets.ISO_8859_1)
    assertTrue(out.exists()) { "java didn't run\n$context" }
    assertEquals(exitCode, process.exitValue(), context)
    val actual = Print.read(out)
    assertEquals(taskArgs + userArgs, actual.filter { it.first == "arg" }.map { it.second }, context)
    val values = actual.filter { it.first != "arg" }.toMap()
    assertEquals(runDir.toString(), values["dir"], context)
    jvmArgs.forEachIndexed { i, arg -> assertEquals(arg.substringAfter('='), values["prop task.$i"], context) }
    extraJvmArgs.forEachIndexed { i, arg -> assertEquals(arg.substringAfter('='), values["prop extra.$i"], context) }
    set.forEach { (name, value) -> assertEquals(value, values["env $name"], context) }
    assertEquals(emptyList<String>(), values.keys.filter { it == "env FUZZ_UNSET" || it.startsWith("env _rt_") || it.startsWith("env _run_task_") }, context)
    assertEquals(!noBuild, gradleOut.exists(), context)
    if (!noBuild) {
      val gradleArgs = Print.read(gradleOut).filter { it.first == "arg" }.map { it.second }
      assertEquals(listOf("-p", "$root\\.", "--console=plain", ":runServer"), gradleArgs.take(4), context)
      assertTrue(gradleArgs.any { it.endsWith("exportLaunch=$exportDir") }, "$gradleArgs\n$context")
    }
  }

  /** Quotes an argument like java's parser expects: only backslashes before the closing quote are special. */
  private fun quote(arg: String): String = "\"" + arg + "\\".repeat(arg.takeLastWhile { it == '\\' }.length) + "\""

  /** Writes what it was launched with to the file in its first argument, then exits with the code in the second. */
  object Print {
    @JvmStatic
    fun main(args: Array<String>) {
      val entries = args.drop(2).map { "arg" to it } +
        ("dir" to System.getProperty("user.dir")) +
        System.getProperties().stringPropertyNames().map { "prop $it" to System.getProperty(it) } +
        System.getenv().map { "env ${it.key}" to it.value }
      val encoder = Base64.getEncoder()
      Path.of(args[0]).writeText(entries.joinToString("\n") { (key, value) -> encoder.encodeToString(key.toByteArray()) + " " + encoder.encodeToString(value.toByteArray()) })
      exitProcess(args[1].toInt())
    }

    fun read(file: Path): List<Pair<String, String>> = file.readLines().map { line ->
      line.split(' ', limit = 2).map { String(Base64.getDecoder().decode(it)) }.let { it[0] to it[1] }
    }
  }
}
