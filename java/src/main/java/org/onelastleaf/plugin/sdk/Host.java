package org.onelastleaf.plugin.sdk;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import oll.protocol.Common;
import oll.protocol.Config;
import oll.protocol.Plugin;

final class Host {
    // Suppress ordinary late replies without retaining tombstones for the
    // lifetime of a long-running plugin session.
    static final int MAX_RETIRED_REQUESTS = 4_096;
    private static final int PREFERRED_ARTIFACT_CHUNK_BYTES = 64 * 1024;
    private static final int MAXIMUM_ARTIFACT_FILE_NAME_BYTES = 191;

    // Once oll accepts an artifact, its start/finish exchange must settle even
    // if user-facing job output has already been closed for cancellation.
    private enum RequestMode {
        JOB(false, false),
        ARTIFACT_START(false, true),
        ARTIFACT_SETTLEMENT(true, true);

        private final boolean allowedDuringCancellation;
        private final boolean survivesCancellation;

        RequestMode(boolean allowedDuringCancellation, boolean survivesCancellation) {
            this.allowedDuringCancellation = allowedDuringCancellation;
            this.survivesCancellation = survivesCancellation;
        }
    }

    private record Pending(
        Common.TraceContext trace,
        JobScope scope,
        RequestMode mode,
        CompletableFuture<Plugin.PluginEnvelope> response
    ) {}

    private record PreparedArtifact(
        Plugin.ArtifactDescriptor descriptor,
        int chunkBytes,
        long chunkCount
    ) {}

    private record TransferOutcome(PreparedArtifact artifact, Throwable failure) {}

    private static final class Registration {
        private long messageId;
        private Pending pending;
    }

    private static final class RetiredRequests {
        private final LinkedHashSet<Long> messageIds = new LinkedHashSet<>();

        synchronized void add(long messageId) {
            messageIds.add(messageId);
            if (messageIds.size() > MAX_RETIRED_REQUESTS) {
                var oldest = messageIds.iterator();
                oldest.next();
                oldest.remove();
            }
        }

        synchronized boolean remove(long messageId) {
            return messageIds.remove(messageId);
        }
    }

    private final Sender sender;
    private final long maximumArtifactChunkBytes;
    private final long maximumCallDepth;
    private final Executor artifactExecutor;
    private final ConcurrentHashMap<Long, Pending> pending = new ConcurrentHashMap<>();
    private final RetiredRequests retiredRequests = new RetiredRequests();

    Host(
        Sender sender,
        long maximumArtifactChunkBytes,
        long maximumCallDepth,
        Executor artifactExecutor
    ) {
        this.sender = sender;
        this.maximumArtifactChunkBytes = maximumArtifactChunkBytes;
        this.maximumCallDepth = maximumCallDepth;
        this.artifactExecutor = artifactExecutor;
    }

    long maximumCallDepth() { return maximumCallDepth; }

    CompletionStage<Plugin.HostCallResponse> call(
        JobScope scope,
        Common.TraceContext trace,
        Plugin.HostCallRequest call
    ) {
        Objects.requireNonNull(call, "call");
        return request(scope, trace, Plugin.PluginEnvelope.newBuilder().setHostCall(call))
            .thenApply(envelope -> switch (envelope.getPayloadCase()) {
                case HOST_RESULT -> {
                    if (envelope.getHostResult().getResultCase()
                        == Plugin.HostCallResponse.ResultCase.ERROR) {
                        throw new HostException(envelope.getHostResult().getError());
                    }
                    yield envelope.getHostResult();
                }
                case PROTOCOL_ERROR -> throw new HostException(envelope.getProtocolError());
                default -> throw new IllegalStateException(
                    "host call received another response kind");
            });
    }

    CompletionStage<Config.GetConfigResponse> getConfig(
        JobScope scope,
        Common.TraceContext trace,
        Config.ConfigPath path
    ) {
        var get = Config.GetConfigRequest.newBuilder();
        if (path != null) get.setPath(path);
        return call(
            scope,
            trace,
            Plugin.HostCallRequest.newBuilder().setGetConfig(get).build()
        ).thenApply(response -> {
            if (response.getResultCase() != Plugin.HostCallResponse.ResultCase.GET_CONFIG) {
                throw new IllegalStateException("GetConfig received another response kind");
            }
            return response.getGetConfig();
        });
    }

    CompletionStage<Config.InvokeConfigFunctionResponse> invokeConfigFunction(
        JobScope scope,
        Common.TraceContext trace,
        Config.ConfigFunctionRef function,
        java.util.List<Config.ConfigValue> arguments
    ) {
        var invocation = Config.InvokeConfigFunctionRequest.newBuilder()
            .setFunction(Objects.requireNonNull(function, "function"))
            .addAllArguments(java.util.List.copyOf(arguments));
        return call(
            scope,
            trace,
            Plugin.HostCallRequest.newBuilder().setInvokeConfigFunction(invocation).build()
        ).thenApply(response -> {
            if (response.getResultCase()
                != Plugin.HostCallResponse.ResultCase.INVOKE_CONFIG_FUNCTION) {
                throw new IllegalStateException(
                    "InvokeConfigFunction received another response kind");
            }
            return response.getInvokeConfigFunction();
        });
    }

    void log(
        JobScope scope,
        Common.TraceContext trace,
        Common.LogLevel level,
        String target,
        String message,
        Map<String, Config.ConfigValue> fields
    ) {
        var now = Instant.now();
        var timestamp = Timestamp.newBuilder()
            .setSeconds(now.getEpochSecond())
            .setNanos(now.getNano());
        var envelope = Plugin.PluginEnvelope.newBuilder().setLog(
            Plugin.LogRecord.newBuilder()
                .setTimestamp(timestamp)
                .setLevel(Objects.requireNonNull(level, "level"))
                .setTarget(Objects.requireNonNull(target, "target"))
                .setMessage(Objects.requireNonNull(message, "message"))
                .putAllFields(Map.copyOf(fields)));
        scope.whileOpen(() -> sender.send(
                null,
                trace,
                envelope));
    }

    CompletionStage<Plugin.ArtifactDescriptor> storeArtifact(
        JobScope scope,
        Cancellation cancellation,
        Common.TraceContext trace,
        String jobId,
        Common.PluginArtifactId artifactId,
        Path source,
        String fileName,
        String mediaType
    ) {
        Objects.requireNonNull(source, "source");
        validateArtifactIdentity(artifactId, fileName, mediaType);
        scope.beginArtifactOperation();
        var operation = executeArtifactTask(
            () -> prepareArtifact(
                scope, cancellation, artifactId, source, fileName, mediaType)
        ).thenCompose(prepared -> request(
            scope,
            trace,
            Plugin.PluginEnvelope.newBuilder().setArtifactStart(
                Plugin.ArtifactTransferStart.newBuilder()
                    .setJobId(Common.PluginJobId.newBuilder().setValue(jobId))
                    .setArtifact(prepared.descriptor())
                    .setChunkCount((int) prepared.chunkCount())),
            RequestMode.ARTIFACT_START
        ).thenApply(accepted -> {
            if (accepted.getPayloadCase()
                    != Plugin.PluginEnvelope.PayloadCase.ARTIFACT_ACCEPTED
                || !accepted.getArtifactAccepted().getArtifactId().equals(artifactId)) {
                throw new IllegalStateException("host did not accept artifact");
            }
            return prepared;
        })).thenCompose(prepared -> transferArtifact(
            scope, cancellation, trace, source, prepared
        ).handle((ignored, failure) -> new TransferOutcome(
            prepared,
            unwrapCompletion(failure))))
            .thenCompose(outcome -> finishArtifactTransfer(
                scope,
                trace,
                artifactId,
                outcome));
        return trackArtifactOperation(scope, operation);
    }

    void route(Plugin.PluginEnvelope envelope) {
        var waiter = pending.remove(envelope.getReplyTo());
        if (waiter == null) {
            if (retiredRequests.remove(envelope.getReplyTo())) return;
            throw new IllegalStateException("host response names no pending request");
        }
        if (!waiter.trace().equals(envelope.getTrace())) {
            var error = new IllegalStateException("host response changed trace context");
            complete(waiter.response(), null, error);
            throw error;
        } else if (waiter.mode().survivesCancellation
            ? !waiter.scope().isSettling()
            : !waiter.scope().isOpen()) {
            complete(waiter.response(), null, new CancellationException(
                "job ended before its host response arrived"));
        } else {
            complete(waiter.response(), envelope, null);
        }
    }

    void cancel(JobScope scope, Throwable error) {
        failPendingRequests(scope, error, false);
    }

    void finish(JobScope scope, Throwable error) {
        failPendingRequests(scope, error, true);
    }

    void close(Throwable error) {
        failPendingRequests(null, error, true);
    }

    private void failPendingRequests(
        JobScope scope,
        Throwable error,
        boolean includeArtifactSettlement
    ) {
        pending.forEach((messageId, request) -> {
            if ((scope == null || request.scope() == scope)
                && (includeArtifactSettlement || !request.mode().survivesCancellation)
                && pending.remove(messageId, request)) {
                retiredRequests.add(messageId);
                complete(request.response(), null, error);
            }
        });
    }

    private PreparedArtifact prepareArtifact(
        JobScope scope,
        Cancellation cancellation,
        Common.PluginArtifactId artifactId,
        Path source,
        String fileName,
        String mediaType
    ) {
        requireActive(scope, cancellation);
        var digest = sha256();
        long size = digest(source, digest, scope, cancellation);
        int chunkBytes = Long.compareUnsigned(
            maximumArtifactChunkBytes,
            PREFERRED_ARTIFACT_CHUNK_BYTES) >= 0
                ? PREFERRED_ARTIFACT_CHUNK_BYTES
                : Math.toIntExact(maximumArtifactChunkBytes);
        long chunkCount = size == 0 ? 0 : Math.floorDiv(size - 1, chunkBytes) + 1;
        if (chunkCount > 0xffff_ffffL) {
            throw new IllegalArgumentException(
                "artifact requires more chunks than the protocol can represent");
        }
        var descriptor = Plugin.ArtifactDescriptor.newBuilder()
            .setArtifactId(artifactId)
            .setFileName(fileName)
            .setMediaType(mediaType)
            .setSizeBytes(size)
            .setSha256(ByteString.copyFrom(digest.digest()))
            .build();
        return new PreparedArtifact(descriptor, chunkBytes, chunkCount);
    }

    private CompletionStage<Void> transferArtifact(
        JobScope scope,
        Cancellation cancellation,
        Common.TraceContext trace,
        Path source,
        PreparedArtifact prepared
    ) {
        return executeArtifactTask(() -> {
            var digest = sha256();
            byte[] buffer = new byte[prepared.chunkBytes()];
            long remaining = prepared.descriptor().getSizeBytes();
            var cancellationSignal = cancellation.future().toCompletableFuture();
            try (InputStream input = Files.newInputStream(source)) {
                for (long index = 0; index < prepared.chunkCount(); index++) {
                    requireActive(scope, cancellation);
                    int chunkIndex = (int) index;
                    int expected = Math.toIntExact(Math.min(remaining, buffer.length));
                    int read = input.readNBytes(buffer, 0, expected);
                    if (read != expected) {
                        throw new IOException("artifact changed while it was being transferred");
                    }
                    digest.update(buffer, 0, read);
                    var chunk = Plugin.PluginEnvelope.newBuilder().setArtifactChunk(
                        Plugin.ArtifactTransferChunk.newBuilder()
                            .setArtifactId(prepared.descriptor().getArtifactId())
                            .setChunkIndex(chunkIndex)
                            .setData(ByteString.copyFrom(buffer, 0, read)));
                    var written = scope.whileOpen(() -> sender.sendWhenReady(
                        null,
                        trace,
                        chunk));
                    CompletableFuture.anyOf(
                        written.toCompletableFuture(),
                        cancellationSignal).join();
                    requireActive(scope, cancellation);
                    remaining -= read;
                }
                if (remaining != 0 || input.read() != -1
                    || !prepared.descriptor().getSha256().equals(
                        ByteString.copyFrom(digest.digest()))) {
                    throw new IOException("artifact changed while it was being transferred");
                }
            } catch (IOException error) {
                throw new CompletionException(error);
            }
            return null;
        });
    }

    private CompletionStage<Plugin.ArtifactDescriptor> finishArtifactTransfer(
        JobScope scope,
        Common.TraceContext trace,
        Common.PluginArtifactId artifactId,
        TransferOutcome outcome
    ) {
        return request(
            scope,
            trace,
            Plugin.PluginEnvelope.newBuilder().setArtifactComplete(
                Plugin.ArtifactTransferComplete.newBuilder().setArtifactId(artifactId)),
            RequestMode.ARTIFACT_SETTLEMENT
        ).handle((stored, finishFailure) -> {
            if (outcome.failure() != null) {
                if (finishFailure != null) {
                    var cleanupFailure = unwrapCompletion(finishFailure);
                    if (cleanupFailure != outcome.failure()) {
                        outcome.failure().addSuppressed(cleanupFailure);
                    }
                }
                throw propagate(outcome.failure());
            }
            if (finishFailure != null) throw propagate(unwrapCompletion(finishFailure));
            if (stored.getPayloadCase() == Plugin.PluginEnvelope.PayloadCase.PROTOCOL_ERROR) {
                throw new HostException(stored.getProtocolError());
            }
            if (stored.getPayloadCase() != Plugin.PluginEnvelope.PayloadCase.ARTIFACT_STORED
                || !stored.getArtifactStored().getArtifactId().equals(artifactId)) {
                throw new IllegalStateException("host did not store artifact");
            }
            scope.recordStored(outcome.artifact().descriptor());
            return outcome.artifact().descriptor();
        });
    }

    private long digest(
        Path source,
        MessageDigest digest,
        JobScope scope,
        Cancellation cancellation
    ) {
        byte[] buffer = new byte[PREFERRED_ARTIFACT_CHUNK_BYTES];
        long size = 0;
        try (InputStream input = Files.newInputStream(source)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                requireActive(scope, cancellation);
                digest.update(buffer, 0, read);
                size = Math.addExact(size, read);
            }
            return size;
        } catch (IOException error) {
            throw new CompletionException(error);
        } catch (ArithmeticException error) {
            throw new CompletionException(
                new IOException("artifact size exceeded the protocol range", error));
        }
    }

    private CompletionStage<Plugin.PluginEnvelope> request(
        JobScope scope,
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope
    ) {
        return request(scope, trace, envelope, RequestMode.JOB);
    }

    private CompletionStage<Plugin.PluginEnvelope> request(
        JobScope scope,
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope,
        RequestMode mode
    ) {
        Objects.requireNonNull(trace, "trace");
        var response = new CompletableFuture<Plugin.PluginEnvelope>();
        var registration = new Registration();
        try {
            Supplier<Long> enqueue = () -> sender.send(
                null,
                trace,
                envelope,
                messageId -> {
                    registration.messageId = messageId;
                    registration.pending = new Pending(trace, scope, mode, response);
                    if (pending.putIfAbsent(messageId, registration.pending) != null) {
                        throw new IllegalStateException("duplicate pending request ID");
                    }
                });
            if (mode.allowedDuringCancellation) {
                scope.whileSettling(enqueue);
            } else {
                scope.whileOpen(enqueue);
            }
        } catch (RuntimeException error) {
            if (registration.pending != null) {
                pending.remove(registration.messageId, registration.pending);
            }
            response.completeExceptionally(error);
        }
        response.whenComplete((ignored, error) -> {
            if (registration.pending != null) {
                if (pending.remove(registration.messageId, registration.pending)) {
                    retiredRequests.add(registration.messageId);
                }
            }
        });
        return response;
    }

    private <T> CompletionStage<T> executeArtifactTask(Supplier<T> task) {
        try {
            return CompletableFuture.supplyAsync(task, artifactExecutor);
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    private CompletionStage<Plugin.ArtifactDescriptor> trackArtifactOperation(
        JobScope scope,
        CompletionStage<Plugin.ArtifactDescriptor> operation
    ) {
        var exposed = new CompletableFuture<Plugin.ArtifactDescriptor>();
        operation.whenComplete((descriptor, failure) -> {
            Throwable outcome = unwrapCompletion(failure);
            try {
                scope.finishArtifactOperation(outcome);
            } catch (RuntimeException trackingFailure) {
                if (outcome == null) outcome = trackingFailure;
                else outcome.addSuppressed(trackingFailure);
            }
            if (outcome == null) exposed.complete(descriptor);
            else exposed.completeExceptionally(outcome);
        });
        return exposed.minimalCompletionStage();
    }

    private static Throwable unwrapCompletion(Throwable error) {
        if (error instanceof CompletionException completion && completion.getCause() != null) {
            return completion.getCause();
        }
        return error;
    }

    private static RuntimeException propagate(Throwable error) {
        if (error instanceof RuntimeException runtime) return runtime;
        if (error instanceof Error fatal) throw fatal;
        return new CompletionException(error);
    }

    private void complete(
        CompletableFuture<Plugin.PluginEnvelope> future,
        Plugin.PluginEnvelope value,
        Throwable error
    ) {
        Runnable completion = error == null
            ? () -> future.complete(value)
            : () -> future.completeExceptionally(error);
        Thread.startVirtualThread(completion);
    }

    private static void validateArtifactIdentity(
        Common.PluginArtifactId artifactId,
        String fileName,
        String mediaType
    ) {
        Objects.requireNonNull(artifactId, "artifactId");
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(mediaType, "mediaType");
        byte[] bytes = fileName.getBytes(StandardCharsets.UTF_8);
        if (!org.onelastleaf.plugin.sdk.Plugin.UUID_V4
                .matcher(artifactId.getValue()).matches()
            || bytes.length == 0
            || bytes.length > MAXIMUM_ARTIFACT_FILE_NAME_BYTES
            || fileName.equals(".")
            || fileName.equals("..")
            || fileName.indexOf('\0') >= 0
            || fileName.indexOf('/') >= 0
            || mediaType.isEmpty()) {
            throw new IllegalArgumentException("artifact identity or metadata is invalid");
        }
    }

    private static void requireActive(JobScope scope, Cancellation cancellation) {
        scope.requireOpen();
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("artifact transfer was cancelled");
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError("Java runtime does not provide SHA-256", impossible);
        }
    }
}
