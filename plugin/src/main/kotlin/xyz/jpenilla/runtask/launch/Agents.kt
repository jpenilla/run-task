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

import xyz.jpenilla.runtask.util.Constants

/**
 * What run tasks do when an AI coding agent runs them through Gradle, configured with the
 * `xyz.jpenilla.run-task.agentGradleRun` Gradle property. Launch exports (used by launch scripts)
 * are always allowed.
 */
internal enum class AgentGradleRunMode(val value: String) {
  ALLOW("allow"),
  NOTE("note"),
  DENY("deny");

  companion object {
    fun parse(value: String?): AgentGradleRunMode {
      if (value == null) {
        return NOTE
      }
      return entries.firstOrNull { it.value == value.trim().lowercase() }
        ?: throw IllegalArgumentException("Invalid value '$value' for ${Constants.Properties.AGENT_GRADLE_RUN}. Valid values: ${entries.joinToString { it.value }}")
    }
  }
}

/**
 * Environment variables that AI coding agents set in the shells they run commands in.
 *
 * `AI_AGENT` is the proposed cross-harness convention (https://github.com/agentsmd/agents.md/issues/136);
 * the others are vendor-specific, for harnesses that don't set it.
 */
private val AGENT_VARIABLES = listOf(
  "AI_AGENT",
  "CLAUDECODE",
  "CODEX_CI",
  "CODEX_THREAD_ID",
  "GEMINI_CLI",
  "CURSOR_AGENT",
  "COPILOT_AGENT",
  "COPILOT_CLI",
  "OPENCODE",
  "AUGMENT_AGENT",
  "CLINE_ACTIVE",
)

/**
 * Returns the environment variable indicating an AI coding agent is running the build, or null.
 */
internal fun detectAgent(environment: Map<String, String>): String? = AGENT_VARIABLES.firstOrNull { name ->
  val value = environment[name]?.trim()
  !value.isNullOrEmpty() && value != "0" && !value.equals("false", ignoreCase = true)
}
