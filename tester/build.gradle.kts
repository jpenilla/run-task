import xyz.jpenilla.runpaper.task.RunServer

plugins {
  java
  id("xyz.jpenilla.run-paper")
  id("xyz.jpenilla.run-velocity")
  id("xyz.jpenilla.run-waterfall")
}

java {
  toolchain {
    languageVersion = JavaLanguageVersion.of(25)
  }
}

runPaper.folia.registerTask()

val paperPlugins = runPaper.downloadPluginsSpec {
  modrinth("minimotd", "Ch5nDFAs")
  github("Hexaoxide", "Carbon", "v3.0.0-beta.39", "carbonchat-paper-3.0.0-beta.39.jar")
  hangar("squaremap", "1.4.4")
  modrinth("luckperms", "b0mk8uS6")
}

tasks {
  withType<RunServer> {
    minecraftVersion("26.3")
    runDirectory.set(layout.projectDirectory.dir("runServer"))
    downloadPlugins.from(paperPlugins)
  }
  runVelocity {
    version("4.3.2-SNAPSHOT")
    runDirectory.set(layout.projectDirectory.dir("runVelocity"))
    downloadPlugins {
      modrinth("minimotd", "B4VwaP78")
      url("https://github.com/Hexaoxide/Carbon/releases/download/v3.0.0-beta.39/carbonchat-velocity-3.0.0-beta.39.jar")
      modrinth("luckperms", "tamnmXad")
    }
  }
  runWaterfall {
    version("1.21")
    runDirectory.set(layout.projectDirectory.dir("runWaterfall"))
  }
}
