package org.onelastleaf.plugin.sdk.scala

import java.util.concurrent.CompletableFuture
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test
import org.onelastleaf.plugin.sdk.ActionResult

final class PluginTest:
  @Test def buildsFacade(): Unit =
    assertDoesNotThrow(() =>
      Plugin("org.example.test", "0.1.0")
        .action("string", "string")((_, _) => "value")
        .resultAction("result", "result")((_, _) => ActionResult.string("value"))
        .asyncAction("async", "async")((_, _) =>
          CompletableFuture.completedFuture(ActionResult.string("value"))
        )
    )
