package org.onelastleaf.plugin.sdk.scala

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test

final class PluginTest:
  @Test def buildsFacade(): Unit =
    assertDoesNotThrow(() => Plugin("org.example.test", "0.1.0"))
