package org.onelastleaf.plugin.sdk.scala

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import org.onelastleaf.plugin.sdk.{ActionContext, ActionResult}
import scala.jdk.CollectionConverters.*

final class Plugin private (private val builder: org.onelastleaf.plugin.sdk.Plugin.Builder):
  def action(name: String, description: String)(
      handler: (ActionContext, Seq[String]) => String
  ): Plugin =
    builder.action(name, description, (context, arguments) =>
      CompletableFuture.completedFuture(ActionResult.string(handler(context, arguments.asScala.toSeq)))
    )
    this

  def run(): CompletionStage[Void] = builder.build().run()

object Plugin:
  def apply(id: String, version: String): Plugin =
    new Plugin(org.onelastleaf.plugin.sdk.Plugin.builder(id, version))
