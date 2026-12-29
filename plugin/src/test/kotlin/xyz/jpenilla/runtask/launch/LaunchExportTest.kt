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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.system.exitProcess

class LaunchExportTest {
  private val trickyValues = listOf(
    "plain",
    "with space",
    "back\\slash \\\\double",
    "C:\\Program Files (x86)\\java\\",
    "\"double\" 'single' `tick` \$HOME",
    "percent 100% and %PATH%",
    "tab\there # not a comment",
    "",
    "ünïcödé",
  )

  private val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

  @Test
  fun argFileRoundTrip(@TempDir dir: Path) {
    val java = Path.of(System.getProperty("java.home"), "bin", if (isWindows) "java.exe" else "java").toString()
    val argFile = dir.resolve("test.args")
    val props = trickyValues.mapIndexed { i, value -> "-Dtest.$i=$value" }
    argFile.writeText((props + "-XshowSettings:properties" + "-version").joinToString("\n") { argFileQuote(it) })

    val output = run(listOf(java, "@$argFile"))
    for ((i, value) in trickyValues.withIndex()) {
      val line = output.lines().single { it.trim().startsWith("test.$i =") }
      assertEquals("test.$i = $value".trimEnd(), line.trim(), "argfile value $i")
    }
  }

  @Test
  fun shQuoteRoundTrip() {
    assumeTrue(!isWindows && File("/bin/sh").exists())
    val script = "printf '%s\\n' " + trickyValues.joinToString(" ") { shQuote(it) }
    assertEquals(trickyValues, run(listOf("/bin/sh", "-c", script)).lines().dropLast(1))
  }

  @Test
  fun shWordQuotesOnlyWhenNeeded() {
    assertEquals("--task=runServer", shWord("--task=runServer"))
    assertEquals(":sub:generateLaunchScript", shWord(":sub:generateLaunchScript"))
    assertEquals("'--name=my server.sh'", shWord("--name=my server.sh"))
    assertEquals("'--dir=\$x\"`'", shWord("--dir=\$x\"`"))
    assertEquals("''", shWord(""))
  }

  @Test
  fun mainArgs() {
    val jar = File("/srv/server.jar")
    assertEquals(
      listOf("-jar", jar.absolutePath, "--nogui"),
      javaMainArgs(listOf(jar), null, listOf("--nogui")),
    )
    val other = File("/srv/lib.jar")
    assertEquals(
      listOf("-cp", jar.absolutePath + File.pathSeparator + other.absolutePath, "com.example.Main"),
      javaMainArgs(listOf(jar, other), "com.example.Main", emptyList()),
    )
    assertEquals(listOf("Main"), javaMainArgs(emptyList(), "Main", emptyList()))
    assertThrows<IllegalStateException> { javaMainArgs(listOf(jar, other), null, emptyList()) }
  }

  @Test
  fun environmentDifference() {
    val current = mapOf("KEEP" to "1", "CHANGE" to "old", "REMOVE" to "x")
    val task = mapOf<String, Any?>("KEEP" to "1", "CHANGE" to "new", "ADD" to 5)
    val diff = environmentDifference(task, current)
    assertEquals(mapOf("ADD" to "5", "CHANGE" to "new"), diff.set)
    assertEquals(listOf("REMOVE"), diff.unset)
  }

  private fun launch(
    javaExecutable: String = "/jdk/bin/java",
    environment: LaunchSpec.Environment = LaunchSpec.Environment(emptyMap(), emptyList()),
    jvmArgs: List<String> = listOf("-Da=b"),
    mainArgs: List<String> = listOf("-jar", "/srv/server.jar", "--nogui"),
  ) = LaunchSpec(
    task = ":runServer",
    workingDirectory = "/project/run",
    environment = environment,
    javaExecutable = javaExecutable,
    javaVersion = 21,
    jvmArgs = jvmArgs,
    mainArgs = mainArgs,
  )

  @Test
  fun writesLaunchFiles(@TempDir dir: Path) {
    val env = LaunchSpec.Environment(mapOf("FOO" to "it's \"x\"", "ODD(x86)" to "1"), listOf("BAR", "Other(x86)"))
    // Files the export doesn't own are left alone, in case the directory is shared by mistake
    dir.resolve("unrelated.txt").writeText("keep")
    LaunchFiles.write(dir, launch(environment = env), windows = false)

    assertEquals(
      setOf(LaunchFiles.FORMAT, LaunchFiles.JVM_ARG_FILE, LaunchFiles.MAIN_ARG_FILE, LaunchFiles.SHELL_SCRIPT, "unrelated.txt"),
      dir.listDirectoryEntries().map { it.fileName.toString() }.toSet()
    )
    assertEquals("keep", dir.resolve("unrelated.txt").readText())

    assertEquals(LAUNCH_FORMAT.toString(), dir.resolve(LaunchFiles.FORMAT).readText())
    assertEquals("\"-Da=b\"\n", dir.resolve(LaunchFiles.JVM_ARG_FILE).readText())
    assertEquals("\"-jar\"\n\"/srv/server.jar\"\n\"--nogui\"\n", dir.resolve(LaunchFiles.MAIN_ARG_FILE).readText())
    assertEquals(
      """
      #!/bin/sh
      # Launches ':runServer' without Gradle. Generated by run-task; machine-specific, do not edit or commit.
      # Usage: launch.sh JVM_ARGS [ARGS...]
      cd '/project/run' || exit 1
      jvm_args=${'$'}(printf '%s\n' "${'$'}1" | xargs -n1 printf '%s\n' | sed 's~[^-[:alnum:]+,./:=@_]~\\&~g' | tr '\n' ' ')
      shift
      set -- \
        '-jar' \
        '/srv/server.jar' \
        '--nogui' \
        "${'$'}@"
      eval "set -- ${'$'}jvm_args"' "${'$'}@"'
      exec env -u 'BAR' -u 'Other(x86)' -- \
        'FOO=it'\''s "x"' \
        'ODD(x86)=1' \
        '/jdk/bin/java' \
        '-Da=b' \
        "${'$'}@"

      """.trimIndent(),
      dir.resolve(LaunchFiles.SHELL_SCRIPT).readText(),
    )
  }

  @Test
  fun windowsLauncherUsesArgFile(@TempDir dir: Path) {
    LaunchFiles.write(dir, launch(javaExecutable = "C:\\jdk\\bin\\java.exe"), windows = true)
    val sh = dir.resolve(LaunchFiles.SHELL_SCRIPT).readText()
    val jvmArgFile = dir.resolve(LaunchFiles.JVM_ARG_FILE).toAbsolutePath()
    val mainArgFile = dir.resolve(LaunchFiles.MAIN_ARG_FILE).toAbsolutePath()
    assertTrue(sh.contains("set -- \\\n  '@$mainArgFile' \\\n  \"${'$'}@\"\n"), sh)
    assertTrue(sh.endsWith("exec \\\n  'C:\\jdk\\bin\\java.exe' \\\n  '@$jvmArgFile' \\\n  \"${'$'}@\"\n"), sh)
  }

  @Test
  fun windowsRequiresJava9(@TempDir dir: Path) {
    // Java 8 can't read argument files, which Windows launches depend on
    val java8 = launch(javaExecutable = "C:\\jdk8\\bin\\java.exe").copy(javaVersion = 8)
    assertThrows<IllegalArgumentException> { LaunchFiles.write(dir, java8, windows = true) }
    assertFalse(dir.resolve(LaunchFiles.FORMAT).exists())
    // Elsewhere arguments are passed inline, so Java 8 works
    LaunchFiles.write(dir, java8.copy(javaExecutable = "/jdk8/bin/java"), windows = false)
  }

  @Test
  fun rejectsUnrepresentableValues(@TempDir dir: Path) {
    // env would read a command path containing '=' as an assignment
    val env = LaunchSpec.Environment(mapOf("A" to "1"), emptyList())
    assertThrows<IllegalArgumentException> { LaunchFiles.write(dir, launch(javaExecutable = "/a=b/java", environment = env), windows = false) }
    // Without environment changes there's no env, so it's fine
    LaunchFiles.write(dir, launch(javaExecutable = "/a=b/java"), windows = false)
    // Nothing is written when rendering fails
    val other = dir.resolve("other")
    assertThrows<IllegalArgumentException> { LaunchFiles.write(other, launch(javaExecutable = "/a=b/java", environment = env), windows = false) }
    assertFalse(other.exists())
  }

  @Test
  fun shellLauncherAppliesEnvironment(@TempDir dir: Path) {
    assumeTrue(!isWindows && File("/bin/sh").exists() && File("/usr/bin/env").exists())
    // Launch /usr/bin/env instead of java, so the launched process prints its environment
    val env = LaunchSpec.Environment(mapOf("RT_SET" to "a 'b' \"c\" \$d\nline", "RT_ODD(x86)" to "odd"), listOf("RT_REMOVE", "RT_ODD_REMOVE(x86)"))
    val launch = launch(javaExecutable = "/usr/bin/env", environment = env, jvmArgs = emptyList(), mainArgs = emptyList())
      .copy(workingDirectory = dir.toString())
    LaunchFiles.write(dir, launch, windows = false)

    val process = ProcessBuilder("/bin/sh", dir.resolve(LaunchFiles.SHELL_SCRIPT).toString(), "", "-0").apply {
      environment()["RT_REMOVE"] = "x"
      environment()["RT_KEEP"] = "kept"
    }.start()
    // Variables with names that aren't shell identifiers can't be set from Java's ProcessBuilder
    // on all platforms, so RT_ODD_REMOVE(x86) only checks that unsetting a missing one works
    val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
    assertTrue(process.waitFor(30, TimeUnit.SECONDS))
    assertEquals(0, process.exitValue())
    val vars = output.split('\u0000').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }
    assertEquals("a 'b' \"c\" \$d\nline", vars["RT_SET"])
    assertEquals("odd", vars["RT_ODD(x86)"])
    assertEquals("kept", vars["RT_KEEP"])
    assertFalse("RT_REMOVE" in vars)
  }

  @Test
  fun shellLauncherPlacesExtraJvmArgsAfterTasks(@TempDir dir: Path) {
    assumeTrue(!isWindows && File("/bin/sh").exists() && File("/usr/bin/printf").exists())
    // Launch printf instead of java: the task's JVM arguments start with the format, so each argument is printed in order
    val launch = launch(javaExecutable = "/usr/bin/printf", jvmArgs = listOf("%s|", "-Dtask"), mainArgs = listOf("Main", "from task"))
      .copy(workingDirectory = dir.toString())
    LaunchFiles.write(dir, launch, windows = false)

    // Extra JVM arguments are split like a shell command line, honoring quotes but expanding nothing,
    // and go after the task's own
    val extra = " -Dextra\t*  \"-Dq=a b\" '-Ds=\"x\"' -e \$HOME \$(echo no) `no` "
    val output = run(listOf("/bin/sh", dir.resolve(LaunchFiles.SHELL_SCRIPT).toString(), extra, "from user"))
    assertEquals("-Dtask|-Dextra|*|-Dq=a b|-Ds=\"x\"|-e|\$HOME|\$(echo|no)|`no`|Main|from task|from user|", output)
    // No extra JVM arguments
    assertEquals("-Dtask|Main|from task|", run(listOf("/bin/sh", dir.resolve(LaunchFiles.SHELL_SCRIPT).toString(), "")))
  }

  @Test
  fun batchAssignmentsEscape() {
    assertEquals("set \"A=100%% & <b>\"\n", batchAssignments(listOf("A" to "100% & <b>")))
    // Quotes in the value end and start quoting
    assertEquals("set \"A=x\"y^&z\"&\"\n", batchAssignments(listOf("A" to "x\"y&z\"&")))
    // UTF-8 is only switched to when needed
    assertTrue(" 65001 >nul" in batchAssignments(listOf("A" to "ünïcödé")))
    assertTrue(isBatchAssignable("A", "x"))
    assertTrue(isBatchAssignable("A", "x\ny"))
    assertFalse(isBatchAssignable("A", "x".repeat(8191)))
  }

  @Test
  fun batchWordQuotesOnlyWhenNeeded() {
    assertEquals("--task=runServer", batchWord("--task=runServer"))
    assertEquals("\"--name=my server.sh\"", batchWord("--name=my server.sh"))
    assertEquals("\"--dir=a&b\"", batchWord("--dir=a&b"))
  }

  @Test
  fun batchLauncherOnlyOnWindows(@TempDir dir: Path) {
    val batch = dir.resolve(LaunchFiles.BATCH_SCRIPT)
    LaunchFiles.write(dir, launch(javaExecutable = "C:\\jdk\\bin\\java.exe"), windows = true)
    val text = batch.readText()
    assertTrue("set \"_rt_java=C:\\jdk\\bin\\java.exe\"\r\n" in text, text)
    assertFalse(Regex("(?<!\r)\n").containsMatchIn(text), text)
    LaunchFiles.write(dir, launch(), windows = false)
    assertFalse(batch.exists())
  }

  @Test
  fun batchLauncherPassesEverythingThrough(@TempDir temp: Path) {
    assumeTrue(isWindows)
    val dir = temp.resolve("sp ace & 100% !x! ^ü").createDirectories()
    val env = LaunchSpec.Environment(
      mapOf("RT_SET" to "a 'b' \"c&d\" e&f|g<h>^ %PATH% 100% !x! ünï", "RT_ODD(x86)" to "odd", "RT_LINES" to "a\nb & \"c\nd&\"\r\n%PATH% %# %/ %~- !x! ^", "RT_EMPTY" to ""),
      listOf("RT_REMOVE", "RT_MISSING"),
    )
    val jvmArgs = listOf("-Dtask=a b&c %PATH% !x! ^ \"q\"")
    val launch = launch(
      javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
      environment = env,
      jvmArgs = jvmArgs,
      mainArgs = listOf("-cp", System.getProperty("java.class.path"), PrintLaunch::class.java.name, "from task & !y! %PATH%"),
    ).copy(workingDirectory = dir.toString())
    LaunchFiles.write(dir, launch, windows = true)

    val output = temp.resolve("output.txt")
    val process = ProcessBuilder("cmd.exe", "/d", "/c", LaunchFiles.BATCH_SCRIPT).directory(dir.toFile()).redirectErrorStream(true).apply {
      environment()["RT_REMOVE"] = "x"
      environment()["RT_KEEP"] = "kept"
      environment()["_rt_jvm_args"] = "-Dprint.to=\"$output\" -Dprint.exit=7 \"-Dextra=x & y ! ^ %PATH%\""
      environment()["_rt_args"] = " --world=foo \"b & c\" d!e ^ %PATH% x&y|z"
    }.start()
    val console = process.inputStream.bufferedReader().readText()
    assertTrue(process.waitFor(30, TimeUnit.SECONDS))
    assertEquals(7, process.exitValue(), console)
    val lines = output.readText().lines()
    assertEquals("args=" + listOf("from task & !y! %PATH%", "--world=foo", "b & c", "d!e", "^", "%PATH%", "x&y|z").joinToString("|~|"), lines[0])
    assertEquals("task=a b&c %PATH% !x! ^ \"q\"", lines[1])
    assertEquals("extra=x & y ! ^ %PATH%", lines[2])
    assertEquals("dir=$dir", lines[3])
    assertTrue("RT_LINES=" + env.set["RT_LINES"]!!.replace("\n", "<LF>").replace("\r", "<CR>") in lines, lines.toString())
    assertTrue("Not setting RT_EMPTY," in console, console)
    assertTrue("RT_SET=" + env.set["RT_SET"] in lines, lines.toString())
    assertTrue("RT_ODD(x86)=odd" in lines)
    assertTrue("RT_KEEP=kept" in lines)
    assertFalse(lines.any { it.startsWith("RT_REMOVE=") || it.startsWith("_rt_") }, lines.toString())
  }

  @Test
  fun batchLauncherFailsForUnsupportedValues(@TempDir dir: Path) {
    assumeTrue(isWindows)
    val env = LaunchSpec.Environment(mapOf("A" to "x".repeat(9000)), emptyList())
    LaunchFiles.write(dir, launch(javaExecutable = "C:\\jdk\\bin\\java.exe", environment = env), windows = true)
    val process = ProcessBuilder("cmd.exe", "/d", "/c", LaunchFiles.BATCH_SCRIPT).directory(dir.toFile()).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    assertTrue(process.waitFor(30, TimeUnit.SECONDS))
    assertEquals(1, process.exitValue(), output)
    assertTrue(output.startsWith("Can't launch ':runServer' from a batch file"), output)
  }

  /** Launched by [batchLauncherPassesEverythingThrough]. */
  object PrintLaunch {
    @JvmStatic
    fun main(args: Array<String>) {
      val lines = listOf(
        "args=" + args.joinToString("|~|"),
        "task=" + System.getProperty("task"),
        "extra=" + System.getProperty("extra"),
        "dir=" + System.getProperty("user.dir"),
      ) + System.getenv().map { "${it.key}=${it.value.replace("\n", "<LF>").replace("\r", "<CR>")}" }
      Path.of(System.getProperty("print.to")).writeText(lines.joinToString("\n"))
      exitProcess(System.getProperty("print.exit").toInt())
    }
  }

  private fun run(command: List<String>): String {
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    assertTrue(process.waitFor(30, TimeUnit.SECONDS))
    assertEquals(0, process.exitValue(), output)
    return output
  }
}
