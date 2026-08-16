package org.onelastleaf.plugin.sdk;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import oll.protocol.Common;
import oll.protocol.Config;
import oll.protocol.Plugin;

public final class Host {
    private record Pending(String correlationId, CompletableFuture<Plugin.PluginEnvelope> response) {}

    private final Sender sender;
    private final long maximumArtifactChunkBytes;
    private final int maximumCallDepth;
    private final ConcurrentHashMap<Long, Pending> pending = new ConcurrentHashMap<>();

    Host(Sender sender, long maximumArtifactChunkBytes, int maximumCallDepth) {
        this.sender = sender;
        this.maximumArtifactChunkBytes = maximumArtifactChunkBytes;
        this.maximumCallDepth = maximumCallDepth;
    }

    public long maximumArtifactChunkBytes() { return maximumArtifactChunkBytes; }
    int maximumCallDepth() { return maximumCallDepth; }

    public CompletionStage<Plugin.HostCallResponse> call(
        Common.TraceContext trace,
        Plugin.HostCallRequest request
    ) {
        return request(trace, Plugin.PluginEnvelope.newBuilder().setHostCall(request))
            .thenApply(envelope -> switch (envelope.getPayloadCase()) {
                case HOST_RESULT -> {
                    if (envelope.getHostResult().getResultCase()
                        == Plugin.HostCallResponse.ResultCase.ERROR) {
                        throw new HostException(envelope.getHostResult().getError());
                    }
                    yield envelope.getHostResult();
                }
                case PROTOCOL_ERROR -> throw new HostException(envelope.getProtocolError());
                default -> throw new IllegalStateException("host call received another response kind");
            });
    }

    public CompletionStage<Config.GetConfigResponse> getConfig(
        Common.TraceContext trace,
        Config.ConfigPath path
    ) {
        var request = Config.GetConfigRequest.newBuilder();
        if (path != null) request.setPath(path);
        return call(
            trace,
            Plugin.HostCallRequest.newBuilder().setGetConfig(request).build()
        ).thenApply(response -> {
            if (response.getResultCase() != Plugin.HostCallResponse.ResultCase.GET_CONFIG) {
                throw new IllegalStateException("GetConfig received another response kind");
            }
            return response.getGetConfig();
        });
    }

    public CompletionStage<Config.InvokeConfigFunctionResponse> invokeConfigFunction(
        Common.TraceContext trace,
        Config.ConfigFunctionRef function,
        List<Config.ConfigValue> arguments
    ) {
        var invocation = Config.InvokeConfigFunctionRequest.newBuilder()
            .setFunction(function)
            .addAllArguments(arguments);
        return call(
            trace,
            Plugin.HostCallRequest.newBuilder().setInvokeConfigFunction(invocation).build()
        ).thenApply(response -> {
            if (response.getResultCase() != Plugin.HostCallResponse.ResultCase.INVOKE_CONFIG_FUNCTION) {
                throw new IllegalStateException("InvokeConfigFunction received another response kind");
            }
            return response.getInvokeConfigFunction();
        });
    }

    public void log(
        Common.TraceContext trace,
        Common.LogLevel level,
        String target,
        String message,
        Map<String, Config.ConfigValue> fields
    ) {
        var now = Instant.now();
        var timestamp = Timestamp.newBuilder().setSeconds(now.getEpochSecond()).setNanos(now.getNano());
        sender.send(
            null,
            trace,
            Plugin.PluginEnvelope.newBuilder().setLog(
                Plugin.LogRecord.newBuilder()
                    .setTimestamp(timestamp)
                    .setLevel(level)
                    .setTarget(target)
                    .setMessage(message)
                    .putAllFields(fields)));
    }

    public CompletionStage<Plugin.ArtifactStored> storeArtifact(
        Common.TraceContext trace,
        String jobId,
        Plugin.ArtifactDescriptor artifact,
        List<ByteString> chunks
    ) {
        if (chunks.isEmpty() || chunks.stream().anyMatch(ByteString::isEmpty)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("artifact chunks must be nonempty"));
        }
        if (!artifact.hasArtifactId()
            || !org.onelastleaf.plugin.sdk.Plugin.UUID_V4
                .matcher(artifact.getArtifactId().getValue()).matches()
            || artifact.getFileName().isEmpty() || artifact.getMediaType().isEmpty()
            || artifact.getSha256().size() != 32) {
            return CompletableFuture.failedFuture(
                new IllegalArgumentException("artifact descriptor is invalid"));
        }
        if (chunks.stream().anyMatch(chunk -> chunk.size() > maximumArtifactChunkBytes)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("artifact chunk exceeds the negotiated limit"));
        }
        long size;
        try {
            size = chunks.stream().mapToLong(ByteString::size).reduce(0, Math::addExact);
        } catch (ArithmeticException error) {
            return CompletableFuture.failedFuture(
                new IllegalArgumentException("artifact size overflowed", error));
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            return CompletableFuture.failedFuture(error);
        }
        chunks.forEach(chunk -> digest.update(chunk.asReadOnlyByteBuffer()));
        if (artifact.getSizeBytes() != size
            || !artifact.getSha256().equals(ByteString.copyFrom(digest.digest()))) {
            return CompletableFuture.failedFuture(
                new IllegalArgumentException(
                    "artifact size or SHA-256 does not match its bytes"));
        }
        return request(
            trace,
            Plugin.PluginEnvelope.newBuilder().setArtifactStart(
                Plugin.ArtifactTransferStart.newBuilder()
                    .setJobId(Common.PluginJobId.newBuilder().setValue(jobId))
                    .setArtifact(artifact)
                    .setChunkCount(chunks.size())))
            .thenCompose(accepted -> {
                if (accepted.getPayloadCase() != Plugin.PluginEnvelope.PayloadCase.ARTIFACT_ACCEPTED
                    || !accepted.getArtifactAccepted().getArtifactId().equals(artifact.getArtifactId())) {
                    return CompletableFuture.failedFuture(new IllegalStateException("host did not accept artifact"));
                }
                for (int index = 0; index < chunks.size(); index++) {
                    sender.send(
                        null,
                        trace,
                        Plugin.PluginEnvelope.newBuilder().setArtifactChunk(
                            Plugin.ArtifactTransferChunk.newBuilder()
                                .setArtifactId(artifact.getArtifactId())
                                .setChunkIndex(index)
                                .setData(chunks.get(index))));
                }
                return request(
                    trace,
                    Plugin.PluginEnvelope.newBuilder().setArtifactComplete(
                        Plugin.ArtifactTransferComplete.newBuilder()
                            .setArtifactId(artifact.getArtifactId())));
            })
            .thenApply(stored -> {
                if (stored.getPayloadCase() != Plugin.PluginEnvelope.PayloadCase.ARTIFACT_STORED
                    || !stored.getArtifactStored().getArtifactId().equals(artifact.getArtifactId())) {
                    throw new IllegalStateException("host did not store artifact");
                }
                return stored.getArtifactStored();
            });
    }

    void route(Plugin.PluginEnvelope envelope) {
        var waiter = pending.remove(envelope.getReplyTo());
        if (waiter == null) throw new IllegalStateException("host response names no pending request");
        if (!waiter.correlationId().equals(envelope.getTrace().getCorrelationId())) {
            waiter.response().completeExceptionally(new IllegalStateException("host response changed correlation context"));
        } else {
            waiter.response().complete(envelope);
        }
    }

    private CompletionStage<Plugin.PluginEnvelope> request(
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope
    ) {
        var future = new CompletableFuture<Plugin.PluginEnvelope>();
        long[] id = {0};
        try {
            id[0] = sender.send(null, trace, envelope, messageId -> {
                id[0] = messageId;
                if (pending.putIfAbsent(
                    messageId,
                    new Pending(trace.getCorrelationId(), future)
                ) != null) {
                    throw new IllegalStateException("duplicate pending request ID");
                }
            });
        } catch (Throwable error) {
            if (id[0] != 0) pending.remove(id[0]);
            future.completeExceptionally(error);
        }
        return future.whenComplete((ignored, error) -> pending.remove(id[0]));
    }

    public static final class HostException extends RuntimeException {
        private final Common.ProtocolError error;

        HostException(Common.ProtocolError error) {
            super("host rejected request (" + error.getCode() + "): " + error.getMessage());
            this.error = error;
        }

        public Common.ProtocolError protocolError() { return error; }
    }
}
