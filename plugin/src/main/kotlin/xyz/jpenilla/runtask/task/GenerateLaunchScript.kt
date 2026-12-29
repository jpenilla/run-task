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
package xyz.jpenilla.runtask.task

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault
import xyz.jpenilla.runtask.launch.LAUNCH_FORMAT
import xyz.jpenilla.runtask.launch.LaunchFiles
import xyz.jpenilla.runtask.launch.batchAssignments
import xyz.jpenilla.runtask.launch.batchPercent
import xyz.jpenilla.runtask.launch.batchWord
import xyz.jpenilla.runtask.launch.shQuote
import xyz.jpenilla.runtask.launch.shWord
import xyz.jpenilla.runtask.util.Constants
import xyz.jpenilla.runtask.util.path
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.writeText

/**
 * Generates launch scripts for a run task in this project: a POSIX sh script, and a batch file
 * for Windows. The sh script also works on Windows, from Git Bash.
 *
 * The scripts use Gradle to prepare everything the run task needs, then launch the
 * server or proxy directly, without Gradle in between. They contain no machine-specific
 * paths, so they can be committed.
 *
 * Usage: `./gradlew generateLaunchScript --task=runServer [--name=run-server.sh] [--dir=scripts]`
 */
@DisableCachingByDefault(because = "Generates scripts on demand in the project directory")
public abstract class GenerateLaunchScript : DefaultTask() {
  /**
   * The run task to generate scripts for. Either a task name in this project, or a task path.
   */
  @get:Input
  @get:Optional
  @get:Option(option = "task", description = "The run task to generate launch scripts for, e.g. 'runServer'.")
  public abstract val runTask: Property<String>

  /**
   * The file name of the generated sh script. Defaults to `<run task name>.sh`. The batch file has
   * the same name, with `.bat` instead of `.sh`.
   */
  @get:Input
  @get:Optional
  @get:Option(option = "name", description = "The file name of the generated sh script. Defaults to '<run task name>.sh'. The batch file gets the same name, ending in '.bat'.")
  public abstract val scriptName: Property<String>

  /**
   * The directory to write the scripts to, relative to the project directory. Defaults to the project directory.
   */
  @get:Input
  @get:Optional
  @get:Option(option = "dir", description = "The directory to write the scripts to, relative to the project directory. Defaults to the project directory.")
  public abstract val scriptDirectory: Property<String>

  @get:Internal
  internal abstract val projectPath: Property<String>

  @get:Internal
  internal abstract val projectDirectory: DirectoryProperty

  @get:Internal
  internal abstract val buildDirectory: DirectoryProperty

  /**
   * The directory containing the Gradle wrapper.
   */
  @get:Internal
  internal abstract val rootDirectory: DirectoryProperty

  @get:Internal
  internal abstract val runTaskNames: SetProperty<String>

  init {
    outputs.upToDateWhen { false }
  }

  @TaskAction
  public fun generate() {
    val taskName = resolveRunTaskName()
    val taskPath = taskPath(taskName)
    val name = scriptName.getOrElse("$taskName.sh").let {
      if (it.endsWith(".bat", ignoreCase = true)) it.dropLast(4) + ".sh" else it
    }
    require(name.isNotBlank() && name.none { it == '/' || it == '\\' }) {
      "Invalid script name '$name'. Use --dir to choose where the script is written."
    }

    val projectDir = projectDirectory.path.toAbsolutePath().normalize()
    val outputDir = projectDir.resolve(scriptDirectory.getOrElse(".")).normalize()
    val rootDir = rootDirectory.path.toAbsolutePath().normalize()
    val exportDir = buildDirectory.path.toAbsolutePath().normalize().resolve(Constants.LAUNCH_EXPORT_PATH).resolve(taskName)

    require(rootDir.resolve("gradlew").isRegularFile()) {
      "No Gradle wrapper script 'gradlew' found in $rootDir. Launch scripts invoke Gradle through the wrapper; generate it with the 'wrapper' task."
    }

    val script = outputDir.resolve(name)
    val batchScript = outputDir.resolve(name.removeSuffix(".sh") + ".bat")
    for (file in listOf(script, batchScript)) {
      require(!file.isDirectory()) {
        "Can't write launch script to $file, a directory with that name exists. Choose another name with --name."
      }
    }

    val rootRelative = relativePath(outputDir, rootDir)
    val exportRelative = relativePath(outputDir, exportDir)

    val regenerateArgs = buildList {
      add(taskPath(Constants.Tasks.GENERATE_LAUNCH_SCRIPT))
      add("--task=$taskName")
      if (scriptName.isPresent) add("--name=$name")
      if (scriptDirectory.isPresent) add("--dir=" + projectDir.relativize(outputDir).invariantSeparatorsPathString.ifEmpty { "." })
    }
    // Each word is quoted when needed, so the command can be pasted into a shell as is
    val regenerateCommand = regenerateArgs.joinToString(" ") { shWord(it) }
    val batchRegenerateCommand = regenerateArgs.joinToString(" ") { batchWord(it) }
    // It's also written in a comment, which a line break would end
    require('\n' !in regenerateCommand && '\r' !in regenerateCommand) {
      "Launch script names and directories can't contain line breaks"
    }

    val text = template(
      "launch-script.sh",
      mapOf(
        "@TASK_PATH@" to taskPath,
        "@TASK_PATH_SH@" to shQuote(taskPath),
        "@FORMAT@" to LAUNCH_FORMAT.toString(),
        "@REGENERATE@" to regenerateCommand,
        "@REGENERATE_SH@" to shQuote(regenerateCommand),
        "@ROOT_DIR_SH@" to "\"\$script_dir\"" + shSuffix(rootRelative),
        "@EXPORT_DIR_SH@" to "\"\$script_dir\"" + shSuffix(exportRelative),
        "@LAUNCH_SH@" to LaunchFiles.SHELL_SCRIPT,
        "@JVM_ARG_FILE@" to LaunchFiles.JVM_ARG_FILE,
        "@FORMAT_FILE@" to LaunchFiles.FORMAT,
        "@EXPORT_PROPERTY@" to Constants.Properties.EXPORT_LAUNCH,
        "@EXPORT_TASK_PROPERTY@" to Constants.Properties.EXPORT_LAUNCH_TASK,
        "@FORMAT_PROPERTY@" to Constants.Properties.LAUNCH_FORMAT,
      )
    )

    outputDir.createDirectories()
    script.writeText(text)
    makeExecutable(script)

    logger.lifecycle("Wrote launch script for '{}' to {}", taskPath, script)

    if (!rootDir.resolve("gradlew.bat").isRegularFile()) {
      logger.warn("Not writing {}, because there's no Gradle wrapper script 'gradlew.bat' in {}", batchScript, rootDir)
      return
    }
    val batchText = template(
      "launch-script.bat",
      mapOf(
        "@TASK_PATH_REM@" to batchPercent(taskPath),
        "@FORMAT@" to LAUNCH_FORMAT.toString(),
        "@REGENERATE_REM@" to batchPercent(batchRegenerateCommand),
        "@SETTINGS@" to batchAssignments(
          listOf(
            "_rt_format" to LAUNCH_FORMAT.toString(),
            "_rt_task" to taskPath,
            "_rt_regenerate" to batchRegenerateCommand,
            // Relative to the script, which makes them absolute
            "_rt_root" to batchDirectory(rootRelative),
            "_rt_export" to batchDirectory(exportRelative),
          )
        ).trimEnd(),
        "@LAUNCH_BAT@" to LaunchFiles.BATCH_SCRIPT,
        "@JVM_ARG_FILE@" to LaunchFiles.JVM_ARG_FILE,
        "@FORMAT_FILE@" to LaunchFiles.FORMAT,
        "@EXPORT_PROPERTY@" to Constants.Properties.EXPORT_LAUNCH,
        "@EXPORT_TASK_PROPERTY@" to Constants.Properties.EXPORT_LAUNCH_TASK,
        "@FORMAT_PROPERTY@" to Constants.Properties.LAUNCH_FORMAT,
      )
    )
    // cmd can fail to find labels in batch files with LF line endings
    batchScript.writeText(batchText.replace("\r\n", "\n").replace("\n", "\r\n"))
    logger.lifecycle("Wrote launch script for '{}' to {}", taskPath, batchScript)
  }

  private fun resolveRunTaskName(): String {
    val requested = runTask.orNull?.takeIf { it.isNotBlank() }
      ?: throw IllegalArgumentException(usage("No run task specified."))
    val taskName = if (':' in requested) {
      val ownPrefix = taskPath("")
      require(requested.startsWith(ownPrefix) && ':' !in requested.removePrefix(ownPrefix)) {
        "'$requested' is not a task in project '${projectPath.get()}'. Run the '${Constants.Tasks.GENERATE_LAUNCH_SCRIPT}' task of the project that owns it."
      }
      requested.removePrefix(ownPrefix)
    } else {
      requested
    }
    require(taskName in runTaskNames.get()) {
      usage(
        "'$taskName' is not a run task in project '${projectPath.get()}'. In a multi-project build, run the " +
          "${Constants.Tasks.GENERATE_LAUNCH_SCRIPT} task of the project that owns the run task, " +
          "e.g. ./gradlew :<project>:${Constants.Tasks.GENERATE_LAUNCH_SCRIPT} --task=$taskName"
      )
    }
    return taskName
  }

  private companion object {
    private val DEFAULT_RUN_TASKS = setOf(Constants.Tasks.RUN_SERVER, Constants.Tasks.RUN_VELOCITY, Constants.Tasks.RUN_WATERFALL)
  }

  private fun usage(problem: String): String {
    val self = taskPath(name)
    val available = runTaskNames.get().sorted()
    return buildString {
      append(problem).append("\n\n")
      append("Usage: ./gradlew ").append(self).append(" --task=<run task> [--name=<script name>] [--dir=<directory>]\n\n")
      append("  --task  The run task to generate launch scripts for (required)\n")
      append("  --name  The sh script's file name (default: <task>.sh); the batch file's ends in .bat instead\n")
      append("  --dir   Where to write the scripts, relative to the project directory (default: the project directory)\n\n")
      if (available.isEmpty()) {
        append("Project '").append(projectPath.get()).append("' has no run tasks.")
      } else {
        append("Run tasks in project '").append(projectPath.get()).append("': ").append(available.joinToString())
        val example = available.firstOrNull { it in DEFAULT_RUN_TASKS } ?: available.first()
        append("\n\nExample: ./gradlew ").append(self).append(" --task=").append(example)
      }
    }
  }

  private fun taskPath(taskName: String): String {
    val project = projectPath.get()
    return if (project == ":") ":$taskName" else "$project:$taskName"
  }

  private fun relativePath(from: Path, to: Path): Path = try {
    from.relativize(to)
  } catch (ex: IllegalArgumentException) {
    throw IllegalStateException("Can't express $to relative to $from. The launch script must be on the same drive as the project.", ex)
  }

  private fun shSuffix(relative: Path): String {
    val path = relative.invariantSeparatorsPathString
    return if (path.isEmpty()) "" else shQuote("/$path")
  }

  private fun batchDirectory(relative: Path): String {
    val path = relative.invariantSeparatorsPathString
    return if (path.isEmpty()) "" else path.replace('/', '\\') + "\\"
  }

  private fun template(name: String, replacements: Map<String, String>): String {
    val stream = GenerateLaunchScript::class.java.getResourceAsStream("/xyz/jpenilla/runtask/launch/$name")
      ?: error("Missing launch script template '$name'")
    val text = stream.use { it.readBytes().toString(Charsets.UTF_8) }
    // One pass, so inserted values are never scanned for placeholders themselves
    return Regex("@[A-Z_]+@").replace(text) { match ->
      replacements[match.value] ?: error("Unreplaced placeholder ${match.value} in launch script template '$name'")
    }
  }

  private fun makeExecutable(file: Path) {
    if (!file.exists()) return
    try {
      val permissions = Files.getPosixFilePermissions(file)
      permissions += setOf(PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_EXECUTE)
      Files.setPosixFilePermissions(file, permissions)
    } catch (ex: UnsupportedOperationException) {
      // Not a POSIX file system (e.g. Windows)
    }
  }
}
