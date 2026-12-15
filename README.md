# Run Task Gradle Plugins

[![build](https://img.shields.io/github/actions/workflow/status/jpenilla/run-task/build.yml?branch=master)](https://github.com/jpenilla/run-task/actions)
[![license](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![latest release](https://img.shields.io/gradle-plugin-portal/v/xyz.jpenilla.run-paper?label=latest%20release)](https://plugins.gradle.org/search?term=xyz.jpenilla.run-)

Gradle plugins for downloading, configuring, and running Minecraft servers and proxies.

## Run tasks

A run task sets up a server or proxy with a set of plugins and runs it in its own directory. By default, the server
comes from PaperMC's downloads API, and plugins can be downloaded from Modrinth, Hangar, GitHub Releases, or a URL. The
server and plugins are ordinary Gradle file inputs, though, so they can also come from your build, a dependency
configuration, or anywhere else Gradle can get files. Use run tasks to test what you're developing, or to set up and run
servers in general.

run-task is built the way Gradle intends. Run tasks are regular
[`JavaExec`](https://docs.gradle.org/current/dsl/org.gradle.api.tasks.JavaExec.html) tasks, so JVM arguments, system
properties, and debugging work as usual, and the configuration cache and Java toolchains are supported. The defaults
cover the common cases, but you can change any of them or build on top of them.

## Platform plugins

Each platform has its own plugin. It provides the platform's run task type, which knows how that platform loads plugins,
and registers a default run task with your project's plugin already added:

| Platform | Plugin | Task type | Default task |
|----------|--------|-----------|--------------|
| Paper, Folia | `xyz.jpenilla.run-paper` | `RunServer` | `runServer`, `runFolia` (if enabled) |
| Velocity | `xyz.jpenilla.run-velocity` | `RunVelocity` | `runVelocity` |
| Waterfall | `xyz.jpenilla.run-waterfall` | `RunWaterfall` | `runWaterfall` |

These are the platforms run-task supports out of the box, and their task types are a good starting point for others,
like forks.

## Get started

Head to the [wiki](https://github.com/jpenilla/run-task/wiki) to
[get started](https://github.com/jpenilla/run-task/wiki/Getting-Started), and for guides to plugin downloads, launch
scripts, debugging, and more.

### Server jars that do not recognize `--nogui`

For a Paper or custom server jar that rejects this argument, override the Run Paper task's default:

```kotlin
tasks.runServer {
  noGui.set(false)
}
```
