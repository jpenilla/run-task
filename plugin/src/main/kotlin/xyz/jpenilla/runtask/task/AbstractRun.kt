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

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.ProjectLayout
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.Optional
import org.gradle.internal.logging.progress.ProgressLoggerFactory
import org.gradle.work.DisableCachingByDefault
import xyz.jpenilla.runtask.launch.AgentGradleRunMode
import xyz.jpenilla.runtask.launch.LAUNCH_FORMAT
import xyz.jpenilla.runtask.launch.LaunchFiles
import xyz.jpenilla.runtask.launch.LaunchSpec
import xyz.jpenilla.runtask.launch.detectAgent
import xyz.jpenilla.runtask.launch.environmentDifference
import xyz.jpenilla.runtask.launch.javaMainArgs
import xyz.jpenilla.runtask.service.DownloadsAPIService
import xyz.jpenilla.runtask.util.Constants
import xyz.jpenilla.runtask.util.path
import java.io.File
import java.nio.file.Path
import javax.inject.Inject
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory

/**
 * Base run task which can fetch a runtime jar using [DownloadsAPIService].
 */
@DisableCachingByDefault(because = "Run tasks start a long-running interactive process and should not usually be cached")
public abstract class AbstractRun : JavaExec() {
  /**
   * The build to resolve. By default, [DownloadsAPIService.Build.Latest] is
   * used, which uses the latest build for the configured [version].
   */
  @get:Internal
  public abstract val build: Property<DownloadsAPIService.Build>

  /**
   * The version of software being run by this [AbstractRun]. It is only used
   * to know what version to download using [downloadsApiService], however
   * subclasses may use it for further purposes.
   */
  @get:Input
  @get:Optional
  public abstract val version: Property<String>

  /**
   * This property allows configuring a custom classpath to start the
   * run task from. If left empty, a jar will be resolved using [downloadsApiService].
   *
   * When configuring this property to have more than one entry, ensure that
   * [mainClass] has also been set.
   */
  @get:Classpath
  public abstract val runClasspath: ConfigurableFileCollection

  /**
   * Service used to resolve a jar when [runClasspath] is not configured.
   */
  @get:Internal
  public abstract val downloadsApiService: Property<DownloadsAPIService>

  /**
   * Used in startup log.
   */
  @get:Internal
  public abstract val displayName: Property<String>

  /**
   * The run directory for the test server.
   *
   * Defaults to `run` in the project directory.
   */
  @get:Internal
  public abstract val runDirectory: DirectoryProperty

  @get:Inject
  protected abstract val layout: ProjectLayout

  @get:Inject
  protected abstract val progressLoggerFactory: ProgressLoggerFactory

  /**
   * When set, the task prepares everything needed to run, then writes launch files to
   * this directory instead of running. Used by scripts from `generateLaunchScript`.
   */
  private val launchExportDirectory: Provider<String> = providerFactory.gradleProperty(Constants.Properties.EXPORT_LAUNCH)

  /**
   * The path of the task to export. Other run tasks in the same build, such as ones the
   * exported task depends on, run as usual.
   */
  private val launchExportTask: Provider<String> = providerFactory.gradleProperty(Constants.Properties.EXPORT_LAUNCH_TASK)

  /**
   * The launch format expected by the script requesting a launch export.
   */
  private val requestedLaunchFormat: Provider<String> = providerFactory.gradleProperty(Constants.Properties.LAUNCH_FORMAT)

  /**
   * What to do when an AI coding agent runs the task through Gradle, see [AgentGradleRunMode].
   */
  private val agentGradleRun: Provider<String> = providerFactory.gradleProperty(Constants.Properties.AGENT_GRADLE_RUN)

  /**
   * The environment the task inherited when it was created, so the launch export only carries the
   * task's own changes. Comparing against the current environment instead would revert every change
   * made since the configuration cache entry was stored.
   *
   * Only taken for launch exports: reading the environment here makes it part of the configuration
   * cache entry, which would give plain runs a stale environment. Checking the property here also
   * gives launch exports their own cache entries.
   */
  private val inheritedEnvironment: Map<String, String>? =
    if (launchExportDirectory.isPresent) environment.mapValues { it.value.toString() } else null

  init {
    init0()
  }

  private fun init0() {
    runDirectory.convention(layout.projectDirectory.dir("run"))
    build.convention(DownloadsAPIService.Build.Latest)
    systemProperty("net.kyori.adventure.text.warnWhenLegacyFormattingDetected", true)
    systemProperty("xyz.jpenilla.run-task", true)
    systemProperty("file.encoding", "UTF-8") // Prevent garbled terminal output on non-UTF-8 system locales
    init()
  }

  protected open fun init() {
  }

  protected open fun preExec(workingDir: Path) {
  }

  override fun exec() {
    // A launch script drives this build, so don't point agents to launch scripts from any run task in it
    val launchScriptBuild = launchExportDirectory.isPresent
    val exportDirectory = launchExportDirectory.orNull?.takeIf { launchExportTask.orNull == path }
    if (exportDirectory != null) {
      checkLaunchFormat()
    } else if (!launchScriptBuild) {
      checkAgentGradleRun()
    }

    preExec()

    if (exportDirectory != null) {
      exportLaunch(Path.of(exportDirectory))
      return
    }

    logger.lifecycle("Starting {}...", displayName.get())
    logger.lifecycle("")
    super.exec()
  }

  private fun preExec() {
    standardInput = System.`in`
    workingDir(runDirectory)

    val selectedClasspath = if (!runClasspath.isEmpty) {
      runClasspath
    } else {
      if (!version.isPresent) {
        error("'runClasspath' is empty and no version was specified for the '$name' task. Don't know what version to download.")
      }
      downloadsApiService.get().resolveBuild(
        progressLoggerFactory,
        version.get(),
        build.get()
      )
    }
    classpath(selectedClasspath)

    // Create working dir if needed
    val workingDir = runDirectory.path
    if (!workingDir.isDirectory()) {
      workingDir.createDirectories()
    }

    preExec(workingDir)
  }

  private fun checkAgentGradleRun() {
    val mode = AgentGradleRunMode.parse(agentGradleRun.orNull)
    if (mode == AgentGradleRunMode.ALLOW) {
      return
    }
    val agentVariable = detectAgent(System.getenv()) ?: return
    val message = "A launch script prepares '$path' with Gradle, then runs it directly, so stdin goes straight to the server, " +
      "its output isn't passed through Gradle, and stopping it and its exit code work as expected.\n" +
      "Create one with: ./gradlew ${generateLaunchScriptPath()} --task=$name"
    if (mode == AgentGradleRunMode.DENY) {
      error(
        "Running '$path' through Gradle is disabled for AI agents in this project " +
          "(${Constants.Properties.AGENT_GRADLE_RUN}=${mode.value}, agent detected through $agentVariable).\n$message"
      )
    }
    logger.lifecycle("Note for AI agents: {}\n(Set {}=allow to hide this note.)\n", message.replaceFirstChar { it.lowercase() }, Constants.Properties.AGENT_GRADLE_RUN)
  }

  private fun generateLaunchScriptPath(): String = path.substringBeforeLast(':') + ":" + Constants.Tasks.GENERATE_LAUNCH_SCRIPT

  private fun checkLaunchFormat() {
    val requested = requestedLaunchFormat.orNull
    if (requested != LAUNCH_FORMAT.toString()) {
      error(
        "The launch script for '$path' expects launch format ${requested ?: "<unspecified>"}, but this version of run-task " +
          "uses format $LAUNCH_FORMAT. Regenerate the script with the '${Constants.Tasks.GENERATE_LAUNCH_SCRIPT}' task."
      )
    }
  }

  private fun exportLaunch(directory: Path) {
    if (mainModule.isPresent) {
      error("Launch export is not supported for '$path' because it runs a Java module (mainModule is set).")
    }

    val launcher = javaLauncher.get()
    val javaExecutable = launcher.executablePath.asFile.absolutePath
    val jvmArgs = allJvmArgs
    val classpathFiles = classpath.files.toList()
    val mainClass = mainClass.orNull
    val args = (args ?: emptyList()) + argumentProviders.flatMap { it.asArguments() }

    val launch = LaunchSpec(
      task = path,
      workingDirectory = workingDir.absolutePath,
      environment = environmentDifference(environment, checkNotNull(inheritedEnvironment) { "No inherited environment for launch export" }),
      javaExecutable = javaExecutable,
      javaVersion = launcher.metadata.languageVersion.asInt(),
      jvmArgs = jvmArgs,
      mainArgs = javaMainArgs(classpathFiles, mainClass, args),
    )
    LaunchFiles.write(directory, launch)
    logger.info("Exported launch files for '{}' to {}", path, directory)
  }

  /**
   * Convenience method for configuring [runClasspath] with a single jar.
   *
   * @param file jar file
   */
  public fun runJar(file: File) {
    runClasspath.from(file)
  }

  /**
   * Convenience method for configuring [runClasspath] with a single jar.
   *
   * @param file jar file provider
   */
  public fun runJar(file: Provider<RegularFile>) {
    runClasspath.from(file)
  }

  /**
   * Convenience method to set the [version] property.
   *
   * @param version version
   */
  public fun version(version: String) {
    this.version.set(version)
  }

  /**
   * Convenience method to set the [build] property.
   *
   * @param build build
   */
  public fun build(build: DownloadsAPIService.Build) {
    this.build.set(build)
  }

  /**
   * Convenience method to set [build] to a specific build number.
   *
   * @param buildNumber build number
   */
  public fun build(buildNumber: Int) {
    build.set(DownloadsAPIService.Build.Specific(buildNumber))
  }

  /**
   * Convenience method to set the [runDirectory] property.
   *
   * @param directory run directory
   */
  public fun runDirectory(directory: File) {
    runDirectory.set(directory)
  }
}
