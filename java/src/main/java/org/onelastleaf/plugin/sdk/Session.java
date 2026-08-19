package org.onelastleaf.plugin.sdk;

import com.google.protobuf.ByteString;
import io.grpc.Channel;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import oll.protocol.Common;
import oll.protocol.Plugin;
import oll.protocol.PluginRuntimeGrpc;

final class Session implements StreamObserver<Plugin.PluginEnvelope> {
    private enum State { HOST_HELLO, HOST_READY, READY, CLOSED }
    private record ActiveJob(Cancellation cancellation, CompletableFuture<ActionResult> future) {}

    private final String id;
    private final String version;
    private final Map<String, org.onelastleaf.plugin.sdk.Plugin.RegisteredAction> actions;
    private final Channel channel;
    private final InputStream parentLiveness;
    private final CompletableFuture<Void> completion = new CompletableFuture<>();
    private final Map<String, ActiveJob> jobs = new HashMap<>();
    private State state = State.HOST_HELLO;
    private Sender sender;
    private Host host;
    private long lastHostMessageId;
    private Common.TraceContext handshakeTrace;
    private int maximumCallDepth;
    private int maximumCausalDepth;

    Session(
        String id,
        String version,
        Map<String, org.onelastleaf.plugin.sdk.Plugin.RegisteredAction> actions,
        Channel channel,
        InputStream parentLiveness
    ) {
        this.id = id;
        this.version = version;
        this.actions = actions;
        this.channel = channel;
        this.parentLiveness = parentLiveness;
    }

    CompletionStage<Void> run() {
        var output = PluginRuntimeGrpc.newStub(channel)
            .withMaxInboundMessageSize(org.onelastleaf.plugin.sdk.Plugin.MAXIMUM_ENVELOPE_BYTES)
            .connect(this);
        sender = new Sender(output);
        Thread.ofPlatform().daemon().name("oll-plugin-parent-liveness").start(() -> {
            try {
                parentLiveness.transferTo(java.io.OutputStream.nullOutputStream());
                parentEof();
            } catch (IOException error) {
                parentEof();
            }
        });
        return completion;
    }

    @Override
    public synchronized void onNext(Plugin.PluginEnvelope envelope) {
        try {
            validateEnvelope(envelope);
            if (state == State.HOST_HELLO) {
                acceptHello(envelope);
            } else if (state == State.HOST_READY) {
                acceptReady(envelope);
            } else if (state == State.READY) {
                route(envelope);
            } else {
                throw new IllegalStateException("host sent a message after session close");
            }
        } catch (Throwable error) {
            fail(error);
        }
    }

    @Override public void onError(Throwable error) { fail(error); }
    @Override public void onCompleted() { fail(new IOException("host closed the plugin stream")); }

    private void acceptHello(Plugin.PluginEnvelope envelope) {
        if (envelope.hasReplyTo() || envelope.getPayloadCase() != Plugin.PluginEnvelope.PayloadCase.HOST_HELLO) {
            throw new IllegalStateException("HostHello must be the first host message");
        }
        if (envelope.getSessionId().isEmpty() || envelope.getPluginInstanceId().isEmpty()) {
            throw new IllegalStateException("HostHello envelope omitted its session or instance identity");
        }
        var hello = envelope.getHostHello();
        if (!hello.hasNode() || !hello.getProtocolSchemaSha256().equals(schemaFingerprint())
            || !hello.getPluginId().getValue().equals(id) || hello.getPluginName().getValue().isEmpty()
            || hello.getMaximumCallDepth() == 0 || hello.getMaximumCausalDepth() == 0
            || hello.getMaximumArtifactChunkBytes() == 0) {
            throw new IllegalStateException("HostHello does not describe the expected plugin instance");
        }
        sender.identity(envelope.getSessionId(), envelope.getPluginInstanceId());
        maximumCallDepth = hello.getMaximumCallDepth();
        maximumCausalDepth = hello.getMaximumCausalDepth();
        if (envelope.getTrace().getCallDepth() > maximumCallDepth
            || envelope.getTrace().getCausalDepth() > maximumCausalDepth) {
            throw new IllegalStateException(
                "HostHello exceeds a negotiated trace depth limit");
        }
        host = new Host(sender, hello.getMaximumArtifactChunkBytes(), maximumCallDepth);
        handshakeTrace = envelope.getTrace();
        var pluginHello = Plugin.PluginHello.newBuilder()
            .setPluginId(Common.PluginId.newBuilder().setValue(id))
            .setPluginName(hello.getPluginName())
            .setProtocolSchemaSha256(schemaFingerprint())
            .setPluginVersion(version);
        actions.forEach((name, action) -> pluginHello.addActions(
            Plugin.ActionDescriptor.newBuilder().setName(name).setDescription(action.description())));
        sender.send(null, handshakeTrace, Plugin.PluginEnvelope.newBuilder().setPluginHello(pluginHello));
        state = State.HOST_READY;
    }

    private void acceptReady(Plugin.PluginEnvelope envelope) {
        if (envelope.hasReplyTo() || envelope.getPayloadCase() != Plugin.PluginEnvelope.PayloadCase.READY
            || !envelope.getTrace().getCorrelationId().equals(handshakeTrace.getCorrelationId())) {
            throw new IllegalStateException("host SessionReady must follow PluginHello");
        }
        sender.send(null, handshakeTrace, Plugin.PluginEnvelope.newBuilder().setReady(Plugin.SessionReady.getDefaultInstance()));
        state = State.READY;
    }

    private void route(Plugin.PluginEnvelope envelope) {
        if (envelope.hasReplyTo()) {
            host.route(envelope);
            return;
        }
        switch (envelope.getPayloadCase()) {
            case START_JOB -> startJob(envelope);
            case CANCEL_JOB -> cancelJob(envelope);
            case HEARTBEAT -> sender.send(
                envelope.getMessageId(),
                envelope.getTrace(),
                Plugin.PluginEnvelope.newBuilder().setHeartbeat(envelope.getHeartbeat()));
            case SHUTDOWN -> shutdown(envelope);
            case PROTOCOL_ERROR -> throw new Host.HostException(envelope.getProtocolError());
            default -> throw new IllegalStateException("unexpected host-initiated message");
        }
    }

    private void startJob(Plugin.PluginEnvelope envelope) {
        var request = envelope.getStartJob();
        String jobId = request.getJobId().getValue();
        if (!org.onelastleaf.plugin.sdk.Plugin.UUID_V4.matcher(jobId).matches()
            || jobs.containsKey(jobId)
            || request.getInvocationCase() != Plugin.StartJobRequest.InvocationCase.ACTION) {
            throw new IllegalStateException("invalid StartJobRequest");
        }
        var action = actions.get(request.getAction().getAction());
        if (action == null) throw new IllegalStateException("unknown action " + request.getAction().getAction());
        sender.send(
            envelope.getMessageId(),
            envelope.getTrace(),
            Plugin.PluginEnvelope.newBuilder().setJobAccepted(
                Plugin.JobAccepted.newBuilder().setJobId(request.getJobId())));
        var cancellation = new Cancellation();
        var context = new ActionContext(
            jobId,
            request.hasDeadline() ? request.getDeadline() : null,
            envelope.getTrace(),
            host,
            cancellation,
            envelope.getMessageId());
        var future = new CompletableFuture<ActionResult>();
        if (jobs.putIfAbsent(jobId, new ActiveJob(cancellation, future)) != null) {
            throw new IllegalStateException("duplicate active job ID");
        }
        future.whenComplete((result, error) -> finishJob(jobId, request, envelope.getTrace(), cancellation, result, error));
        CompletableFuture.runAsync(() -> {
            try {
                action.handler().apply(
                    context,
                    List.copyOf(request.getAction().getArgumentsList()))
                    .whenComplete((result, error) -> {
                        if (error == null) future.complete(result);
                        else future.completeExceptionally(error);
                    });
            } catch (Throwable error) {
                future.completeExceptionally(error);
            }
        });
    }

    private synchronized void finishJob(
        String jobId,
        Plugin.StartJobRequest request,
        Common.TraceContext trace,
        Cancellation cancellation,
        ActionResult result,
        Throwable error
    ) {
        jobs.remove(jobId);
        if (cancellation.isCancelled() || state != State.READY) return;
        var update = Plugin.JobUpdate.newBuilder()
            .setJobId(request.getJobId())
            .setProgress(1);
        if (error == null) {
            update.setState(Plugin.JobState.JOB_STATE_SUCCEEDED);
            if (result.result() != null) update.setResult(result.result());
            update.addAllArtifacts(result.artifacts());
        } else {
            update.setState(Plugin.JobState.JOB_STATE_FAILED)
                .setError(Common.ProtocolError.newBuilder()
                    .setCode(Common.ErrorCode.ERROR_CODE_INTERNAL)
                    .setMessage(error.getMessage() == null ? error.toString() : error.getMessage()));
        }
        sender.send(null, trace, Plugin.PluginEnvelope.newBuilder().setJobUpdate(update));
    }

    private void cancelJob(Plugin.PluginEnvelope envelope) {
        String jobId = envelope.getCancelJob().getJobId().getValue();
        var active = jobs.remove(jobId);
        if (active == null) throw new IllegalStateException("cancellation names no active job");
        active.cancellation().cancel();
        active.future().cancel(true);
        sender.send(
            envelope.getMessageId(),
            envelope.getTrace(),
            Plugin.PluginEnvelope.newBuilder().setCancelJobAcknowledged(
                Plugin.CancelJobAcknowledged.newBuilder().setJobId(envelope.getCancelJob().getJobId())));
    }

    private void shutdown(Plugin.PluginEnvelope envelope) {
        state = State.CLOSED;
        jobs.values().forEach(active -> { active.cancellation().cancel(); active.future().cancel(true); });
        jobs.clear();
        sender.send(
            envelope.getMessageId(),
            envelope.getTrace(),
            Plugin.PluginEnvelope.newBuilder().setShutdownAcknowledged(
                Plugin.ShutdownAcknowledged.getDefaultInstance()));
        sender.complete();
        completion.complete(null);
    }

    private void validateEnvelope(Plugin.PluginEnvelope envelope) {
        if (envelope.getMessageId() == 0 || Long.compareUnsigned(envelope.getMessageId(), lastHostMessageId) <= 0) {
            throw new IllegalStateException("host message IDs must be nonzero and strictly increasing");
        }
        if (state != State.HOST_HELLO && (!envelope.getSessionId().equals(sender.sessionId())
            || !envelope.getPluginInstanceId().equals(sender.instanceId()))) {
            throw new IllegalStateException("host envelope belongs to another plugin instance");
        }
        if (!envelope.hasTrace() || envelope.getTrace().getCorrelationId().isEmpty()) {
            throw new IllegalStateException("host omitted correlation context");
        }
        if (maximumCallDepth != 0
            && envelope.getTrace().getCallDepth() > maximumCallDepth) {
            throw new IllegalStateException("host envelope exceeds maximum call depth");
        }
        if (maximumCausalDepth != 0
            && envelope.getTrace().getCausalDepth() > maximumCausalDepth) {
            throw new IllegalStateException("host envelope exceeds maximum causal depth");
        }
        lastHostMessageId = envelope.getMessageId();
    }

    private synchronized void parentEof() {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        jobs.values().forEach(active -> { active.cancellation().cancel(); active.future().cancel(true); });
        jobs.clear();
        completion.complete(null);
    }

    private synchronized void fail(Throwable error) {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        jobs.values().forEach(active -> {
            active.cancellation().cancel();
            active.future().cancel(true);
        });
        jobs.clear();
        completion.completeExceptionally(error);
    }

    private static ByteString schemaFingerprint() {
        return ByteString.copyFrom(
            java.util.HexFormat.of().parseHex(org.onelastleaf.plugin.sdk.Plugin.PROTOCOL_SCHEMA_SHA256));
    }
}
