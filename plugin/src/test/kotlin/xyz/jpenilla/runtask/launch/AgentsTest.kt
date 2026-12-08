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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class AgentsTest {
  @Test
  fun detectsAgents() {
    assertNull(detectAgent(mapOf("PATH" to "/usr/bin")))
    assertEquals("AI_AGENT", detectAgent(mapOf("AI_AGENT" to "claude-code_2-1-339_agent", "CLAUDECODE" to "1")))
    assertEquals("CLAUDECODE", detectAgent(mapOf("CLAUDECODE" to "1")))
    assertEquals("CODEX_THREAD_ID", detectAgent(mapOf("CODEX_THREAD_ID" to "abc")))
    // Explicitly disabled or empty values don't count
    assertNull(detectAgent(mapOf("AI_AGENT" to "", "CLAUDECODE" to "0", "GEMINI_CLI" to "false", "CURSOR_AGENT" to " ")))
  }

  @Test
  fun parsesMode() {
    assertEquals(AgentGradleRunMode.NOTE, AgentGradleRunMode.parse(null))
    assertEquals(AgentGradleRunMode.ALLOW, AgentGradleRunMode.parse("allow"))
    assertEquals(AgentGradleRunMode.DENY, AgentGradleRunMode.parse(" DENY "))
    assertThrows<IllegalArgumentException> { AgentGradleRunMode.parse("fail") }
  }
}
