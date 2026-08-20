package org.onelastleaf.plugin.sdk.kotlin

import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.onelastleaf.plugin.sdk.ActionResult

class PluginDslTest {
    @Test fun createsStringResults() {
        assertEquals("value", stringResult("value").result().stringValue)
    }

    @Test fun exposesSynchronousAndAsynchronousActions() {
        val built = plugin("org.example.kotlin", "0.1.0") {
            action("sync", "sync") { _, _ -> stringResult("sync") }
            asyncAction("async", "async") { _, _ ->
                CompletableFuture.completedFuture(ActionResult.string("async"))
            }
        }

        assertNotNull(built)
    }
}
