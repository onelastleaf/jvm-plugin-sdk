package org.onelastleaf.plugin.sdk.conformance;

import com.google.protobuf.ByteString;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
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
                            context.host().log(
                                context.trace(),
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
                    var chunks = List.of(
                        ByteString.copyFromUtf8("artifact "),
                        ByteString.copyFromUtf8("payload"));
                    var descriptor = Plugin.ArtifactDescriptor.newBuilder()
                        .setArtifactId(Common.PluginArtifactId.newBuilder()
                            .setValue("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"))
                        .setFileName("conformance.txt")
                        .setMediaType("text/plain")
                        .setSizeBytes(16)
                        .setSha256(ByteString.copyFrom(MessageDigest.getInstance("SHA-256")
                            .digest("artifact payload".getBytes(StandardCharsets.UTF_8))))
                        .build();
                    return context.host().storeArtifact(
                        context.trace(), context.jobId(), descriptor, chunks)
                        .thenApply(stored -> new ActionResult(
                            Config.ConfigValue.newBuilder().setStringValue("artifact").build(),
                            List.of(descriptor)));
                } catch (Exception error) {
                    return CompletableFuture.failedFuture(error);
                }
            })
            .build();

        plugin.run().toCompletableFuture().join();
    }
}
