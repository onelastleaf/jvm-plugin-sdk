package org.onelastleaf.plugin.sdk.conformance;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import oll.protocol.Common;
import oll.protocol.Config;
import oll.protocol.Document;
import oll.protocol.Plugin;
import org.onelastleaf.plugin.sdk.ActionResult;

public final class Main {
    private Main() {}

    public static void main(String[] arguments) {
        var plugin = org.onelastleaf.plugin.sdk.Plugin
            .builder("org.onelastleaf.conformance", "0.1.0")
            .action("echo", "Echo arguments", (context, values) ->
                CompletableFuture.completedFuture(ActionResult.string(String.join(" ", values))))
            .action("wait", "Wait for cancellation", (context, values) ->
                context.cancellation().future().thenApply(ignored -> new ActionResult(null, List.of())))
            .action("host", "Exercise host capabilities", (context, values) ->
                context.getConfig().thenCompose(configured -> {
                    if (!configured.hasValue()
                        || configured.getValue().getKindCase()
                            != Config.ConfigValue.KindCase.FUNCTION_VALUE) {
                        return CompletableFuture.failedFuture(
                            new IllegalStateException("GetConfig omitted function"));
                    }
                    return context.invokeConfigFunction(
                        configured.getValue().getFunctionValue(),
                        List.of(Config.ConfigValue.newBuilder().setStringValue("config").build()));
                }).thenCompose(invoked -> {
                    if (invoked.getResultsCount() != 1
                        || invoked.getResults(0).getKindCase()
                            != Config.ConfigValue.KindCase.STRING_VALUE) {
                        return CompletableFuture.failedFuture(new IllegalStateException(
                            "configuration function omitted string result"));
                    }
                    return context.hostCall(Plugin.HostCallRequest.newBuilder()
                        .setReadDocument(Document.ReadDocumentRequest.newBuilder()
                            .setPath(Document.DocumentPath.newBuilder().setValue("/conformance.md"))
                            .setProjection(Document.DocumentProjection.DOCUMENT_PROJECTION_CONTENT))
                        .build()).thenApply(read -> {
                            if (read.getResultCase()
                                    != Plugin.HostCallResponse.ResultCase.READ_DOCUMENT
                                || !read.getReadDocument().hasDocument()
                                || read.getReadDocument().getDocument().getRepresentationCase()
                                    != Document.DocumentSnapshot.RepresentationCase.CONTENT) {
                                throw new IllegalStateException(
                                    "document call omitted text content");
                            }
                            context.log(
                                Common.LogLevel.LOG_LEVEL_INFO,
                                "conformance",
                                "host action complete",
                                Map.of());
                            return ActionResult.string(
                                invoked.getResults(0).getStringValue()
                                    + "|"
                                    + read.getReadDocument().getDocument().getContent());
                        });
                }))
            .action("artifact", "Exercise artifact transfer", (context, values) -> {
                try {
                    var source = Files.createTempFile("oll-sdk-conformance-", ".txt");
                    Files.writeString(source, "artifact payload");
                    return context.storeArtifact(
                        Common.PluginArtifactId.newBuilder()
                            .setValue("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
                            .build(),
                        source,
                        "conformance.txt",
                        "text/plain")
                        .thenApply(descriptor -> new ActionResult(
                            Config.ConfigValue.newBuilder().setStringValue("artifact").build(),
                            List.of(descriptor)))
                        .whenComplete((ignored, error) -> {
                            try {
                                Files.deleteIfExists(source);
                            } catch (Exception cleanupError) {
                                if (error != null) {
                                    error.addSuppressed(cleanupError);
                                } else {
                                    throw new CompletionException(cleanupError);
                                }
                            }
                        });
                } catch (Exception error) {
                    return CompletableFuture.failedFuture(error);
                }
            })
            .build();

        plugin.run().toCompletableFuture().join();
    }
}
