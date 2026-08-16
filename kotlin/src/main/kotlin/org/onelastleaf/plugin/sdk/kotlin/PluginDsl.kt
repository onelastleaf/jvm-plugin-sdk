package org.onelastleaf.plugin.sdk.kotlin

import java.util.concurrent.CompletableFuture
import org.onelastleaf.plugin.sdk.ActionContext
import org.onelastleaf.plugin.sdk.ActionResult
import org.onelastleaf.plugin.sdk.Plugin

class PluginScope internal constructor(internal val builder: Plugin.Builder)

fun plugin(id: String, version: String, configure: PluginScope.() -> Unit): Plugin {
    val scope = PluginScope(Plugin.builder(id, version))
    scope.configure()
    return scope.builder.build()
}

fun PluginScope.action(
    name: String,
    description: String,
    handler: (ActionContext, List<String>) -> ActionResult,
) {
    builder.action(name, description) { context, arguments ->
        CompletableFuture.completedFuture(handler(context, arguments))
    }
}

fun stringResult(value: String): ActionResult = ActionResult.string(value)
