package org.onelastleaf.plugin.sdk;

import io.grpc.Channel;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import oll.protocol.Common;
import oll.protocol.Plugin;
import oll.protocol.PluginRuntimeGrpc;

final class Session implements
    ClientResponseObserver<Plugin.PluginEnvelope, Plugin.PluginEnvelope> {

    private static final double COMPLETED_PROGRESS = 1.0;

    private enum State { HOST_HELLO, HOST_READY, READY, STOPPING, CLOSED }

    private record CancelReply(
        long messageId,
        Common.TraceContext trace,
        Common.PluginJobId jobId
    ) {}

    private record ShutdownReply(long messageId, Common.TraceContext trace) {}

    private static final class ActiveJob {
        private final String id;
        private final Plugin.StartJobRequest request;
        private final Common.TraceContext trace;
        private final Cancellation cancellation = new Cancellation();
        private final JobScope scope = new JobScope();
        private final ArrayList<CancelReply> cancelReplies = new ArrayList<>();
        private Thread invocationThread;
        private boolean cancelling;
        private boolean settlementStarted;

        private ActiveJob(
            String id,
            Plugin.StartJobRequest request,
            Common.TraceContext trace
        ) {
            this.id = id;
            this.request = request;
            this.trace = trace;
        }
    }

    private final String id;
    private final String version;
    private final Map<String, org.onelastleaf.plugin.sdk.Plugin.RegisteredAction> actions;
    private final ExecutorService actionExecutor;
    private final CompletableFuture<Void> completion = new CompletableFuture<>();
    private final Map<String, ActiveJob> jobs = new HashMap<>();
    private State state = State.HOST_HELLO;
    private Sender sender;
    private Host host;
    private long lastHostMessageId;
    private Common.TraceContext handshakeTrace;
    private long maximumCallDepth;
    private long maximumCausalDepth;
    private boolean outboundCloseRequested;
    private ShutdownReply shutdownReply;

    Session(
        String id,
        String version,
        Map<String, org.onelastleaf.plugin.sdk.Plugin.RegisteredAction> actions
    ) {
        this(
            id,
            version,
            actions,
            Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("oll-plugin-action-", 0).factory()));
    }

    Session(
        String id,
        String version,
        Map<String, org.onelastleaf.plugin.sdk.Plugin.RegisteredAction> actions,
        ExecutorService actionExecutor
    ) {
        this.id = id;
        this.version = version;
        this.actions = actions;
        this.actionExecutor = actionExecutor;
    }

    CompletionStage<Void> run(Channel channel, InputStream parentLiveness) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(parentLiveness, "parentLiveness");
        PluginRuntimeGrpc.newStub(channel)
            .withMaxInboundMessageSize(org.onelastleaf.plugin.sdk.Plugin.GRPC_MAXIMUM_MESSAGE_BYTES)
            .connect(this);
        synchronized (this) {
            if (sender == null) {
                throw new IllegalStateException("gRPC did not initialize the plugin request stream");
            }
        }
        Thread.ofPlatform().daemon().name("oll-plugin-parent-liveness").start(() -> {
            try {
                parentLiveness.transferTo(java.io.OutputStream.nullOutputStream());
            } catch (IOException ignored) {
                // An unreadable liveness pipe is equivalent to losing the parent.
            }
            parentEof();
        });
        return completion();
    }

    CompletionStage<Void> completion() { return completion.minimalCompletionStage(); }

    @Override
    public synchronized void beforeStart(
        ClientCallStreamObserver<Plugin.PluginEnvelope> requestStream
    ) {
        if (sender != null) throw new IllegalStateException("plugin stream started twice");
        sender = new Sender(requestStream, this::fail);
    }

    @Override
    public void onNext(Plugin.PluginEnvelope envelope) {
        boolean hostResponse = false;
        try {
            synchronized (this) {
                validateEnvelope(envelope);
                if (state == State.HOST_HELLO) {
                    acceptHello(envelope);
                } else if (state == State.HOST_READY) {
                    acceptReady(envelope);
                } else if (state == State.READY) {
                    if (envelope.hasReplyTo()) {
                        hostResponse = true;
                    } else {
                        routeHostRequest(envelope);
                    }
                } else if (state == State.STOPPING && envelope.hasReplyTo()) {
                    hostResponse = true;
                } else {
                    throw new IllegalStateException(
                        "host sent a message after session shutdown began");
                }
            }
            if (hostResponse) host.route(envelope);
        } catch (RuntimeException error) {
            fail(error);
        } catch (Error error) {
            fail(error);
            throw error;
        }
    }

    @Override
    public void onError(Throwable error) { fail(error); }

    @Override
    public void onCompleted() {
        Throwable error = null;
        synchronized (this) {
            if (state == State.CLOSED) return;
            if (state != State.STOPPING || !jobs.isEmpty() || !outboundCloseRequested) {
                error = new IOException("host closed the plugin stream unexpectedly");
            } else {
                state = State.CLOSED;
            }
        }
        if (error != null) {
            fail(error);
            return;
        }
        host.close(new IOException("plugin session closed"));
        actionExecutor.shutdownNow();
        completion.complete(null);
    }

    private void acceptHello(Plugin.PluginEnvelope envelope) {
        if (envelope.hasReplyTo()
            || envelope.getPayloadCase() != Plugin.PluginEnvelope.PayloadCase.HOST_HELLO) {
            throw new IllegalStateException("HostHello must be the first host message");
        }
        if (envelope.getSessionId().isEmpty() || envelope.getPluginInstanceId().isEmpty()) {
            throw new IllegalStateException(
                "HostHello envelope omitted its session or instance identity");
        }
        var hello = envelope.getHostHello();
        if (!hello.hasNode()) {
            throw new IllegalStateException("HostHello omitted the node identity");
        }
        if (!hello.getPluginId().getValue().equals(id)) {
            throw new IllegalStateException("HostHello names another PluginId");
        }
        if (hello.getPluginName().getValue().isEmpty()) {
            throw new IllegalStateException("HostHello omitted the plugin name");
        }
        if (hello.getMaximumCallDepth() == 0
            || hello.getMaximumCausalDepth() == 0
            || hello.getMaximumArtifactChunkBytes() == 0) {
            throw new IllegalStateException("HostHello contains an invalid negotiated limit");
        }
        sender.identity(envelope.getSessionId(), envelope.getPluginInstanceId());
        maximumCallDepth = Integer.toUnsignedLong(hello.getMaximumCallDepth());
        maximumCausalDepth = Integer.toUnsignedLong(hello.getMaximumCausalDepth());
        if (Integer.toUnsignedLong(envelope.getTrace().getCallDepth()) > maximumCallDepth
            || Integer.toUnsignedLong(envelope.getTrace().getCausalDepth())
                > maximumCausalDepth) {
            throw new IllegalStateException(
                "HostHello exceeds a negotiated trace depth limit");
        }
        host = new Host(
            sender,
            hello.getMaximumArtifactChunkBytes(),
            maximumCallDepth,
            actionExecutor);
        handshakeTrace = envelope.getTrace();
        var pluginHello = Plugin.PluginHello.newBuilder()
            .setPluginId(Common.PluginId.newBuilder().setValue(id))
            .setPluginName(hello.getPluginName())
            .setPluginVersion(version);
        actions.forEach((name, action) -> pluginHello.addActions(
            Plugin.ActionDescriptor.newBuilder()
                .setName(name)
                .setDescription(action.description())));
        sender.send(
            null,
            handshakeTrace,
            Plugin.PluginEnvelope.newBuilder().setPluginHello(pluginHello));
        state = State.HOST_READY;
    }

    private void acceptReady(Plugin.PluginEnvelope envelope) {
        if (envelope.hasReplyTo()
            || envelope.getPayloadCase() != Plugin.PluginEnvelope.PayloadCase.READY
            || !envelope.getTrace().equals(handshakeTrace)) {
            throw new IllegalStateException("host SessionReady must follow PluginHello");
        }
        sender.send(
            null,
            handshakeTrace,
            Plugin.PluginEnvelope.newBuilder().setReady(
                Plugin.SessionReady.getDefaultInstance()));
        state = State.READY;
    }

    private void routeHostRequest(Plugin.PluginEnvelope envelope) {
        switch (envelope.getPayloadCase()) {
            case START_JOB -> startJob(envelope);
            case CANCEL_JOB -> cancelJob(envelope);
            case HEARTBEAT -> sender.send(
                envelope.getMessageId(),
                envelope.getTrace(),
                Plugin.PluginEnvelope.newBuilder().setHeartbeat(envelope.getHeartbeat()));
            case SHUTDOWN -> shutdown(envelope);
            case PROTOCOL_ERROR -> throw new HostException(envelope.getProtocolError());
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
        if (action == null) {
            throw new IllegalStateException(
                "unknown action " + request.getAction().getAction());
        }

        var job = new ActiveJob(jobId, request, envelope.getTrace());
        jobs.put(jobId, job);
        sender.send(
            envelope.getMessageId(),
            envelope.getTrace(),
            Plugin.PluginEnvelope.newBuilder().setJobAccepted(
                Plugin.JobAccepted.newBuilder().setJobId(request.getJobId())));
        var context = new ActionContext(
            jobId,
            request.hasDeadline() ? request.getDeadline() : null,
            envelope.getTrace(),
            host,
            job.cancellation,
            job.scope,
            envelope.getMessageId());
        var arguments = List.copyOf(request.getAction().getArgumentsList());
        try {
            actionExecutor.execute(() -> runAction(job, action, context, arguments));
        } catch (RejectedExecutionException error) {
            actionCompleted(job, null, error);
        }
    }

    private void runAction(
        ActiveJob job,
        org.onelastleaf.plugin.sdk.Plugin.RegisteredAction action,
        ActionContext context,
        List<String> arguments
    ) {
        synchronized (this) {
            if (jobs.get(job.id) != job) return;
            if (job.cancelling || state != State.READY) {
                actionCompleted(job, null, new CancellationException(
                    "action was cancelled before it started"));
                return;
            }
            job.invocationThread = Thread.currentThread();
        }

        CompletionStage<ActionResult> actionResult;
        try {
            actionResult = action.handler().apply(context, arguments);
            if (actionResult == null) {
                throw new IllegalStateException("action handler returned a null CompletionStage");
            }
        } catch (RuntimeException error) {
            actionCompleted(job, null, error);
            return;
        } catch (Error error) {
            fail(error);
            throw error;
        } finally {
            synchronized (this) {
                if (job.invocationThread == Thread.currentThread()) {
                    job.invocationThread = null;
                }
            }
        }
        try {
            actionResult.whenComplete((result, error) ->
                actionCompleted(job, result, unwrap(error)));
        } catch (RuntimeException error) {
            actionCompleted(job, null, error);
        } catch (Error error) {
            fail(error);
            throw error;
        }
    }

    private void actionCompleted(ActiveJob job, ActionResult result, Throwable error) {
        CompletionStage<Void> artifactsSettled;
        try {
            synchronized (this) {
                if (jobs.get(job.id) != job || job.settlementStarted) return;
                job.settlementStarted = true;
                job.invocationThread = null;
                artifactsSettled = job.scope.beginSettlement();
                host.cancel(job.scope, new CancellationException("action stopped accepting work"));
            }
            artifactsSettled.whenComplete((ignored, artifactFailure) ->
                finishAction(job, result, merge(error, unwrap(artifactFailure))));
        } catch (RuntimeException failure) {
            fail(failure);
        } catch (Error failure) {
            fail(failure);
            throw failure;
        }
    }

    private void finishAction(ActiveJob job, ActionResult result, Throwable error) {
        try {
            synchronized (this) {
                if (jobs.get(job.id) != job) return;
                Throwable outcomeError = error;
                if (outcomeError == null && result == null) {
                    outcomeError = new IllegalStateException(
                        "action completed with a null ActionResult");
                }

                if (job.cancelling || state == State.STOPPING) {
                    job.scope.close();
                    host.finish(job.scope, new CancellationException("job was cancelled"));
                    for (var reply : job.cancelReplies) sendCancellationAcknowledgement(reply);
                } else if (state == State.READY) {
                    if (outcomeError == null) {
                        try {
                            job.scope.validateResultArtifacts(result.artifacts());
                        } catch (RuntimeException invalidResult) {
                            outcomeError = invalidResult;
                        }
                    }
                    job.scope.close();
                    host.finish(job.scope, new CancellationException("job completed"));
                    sender.send(
                        null,
                        job.trace,
                        Plugin.PluginEnvelope.newBuilder().setJobUpdate(
                            terminalUpdate(job.request, result, outcomeError)));
                }
                jobs.remove(job.id);
                finishShutdownIfSettled();
            }
        } catch (RuntimeException failure) {
            fail(failure);
        } catch (Error failure) {
            fail(failure);
            throw failure;
        }
    }

    private void cancelJob(Plugin.PluginEnvelope envelope) {
        String jobId = envelope.getCancelJob().getJobId().getValue();
        if (!org.onelastleaf.plugin.sdk.Plugin.UUID_V4.matcher(jobId).matches()) {
            throw new IllegalStateException("CancelJobRequest contains an invalid JobId");
        }
        var reply = new CancelReply(
            envelope.getMessageId(),
            envelope.getTrace(),
            envelope.getCancelJob().getJobId());
        var active = jobs.get(jobId);
        if (active == null) {
            sendCancellationAcknowledgement(reply);
            return;
        }
        active.cancelReplies.add(reply);
        if (active.cancelling) return;
        active.cancelling = true;
        active.scope.beginSettlement();
        requestCancellation(active, envelope.getCancelJob().getReason());
    }

    private void requestCancellation(
        ActiveJob job,
        Plugin.JobCancellationReason reason
    ) {
        executeBackground(() -> {
            host.cancel(job.scope, new CancellationException("job cancellation requested"));
            job.cancellation.cancel(reason);
            Thread invocation;
            synchronized (this) {
                invocation = job.invocationThread;
            }
            if (invocation != null) invocation.interrupt();
        });
    }

    private void shutdown(Plugin.PluginEnvelope envelope) {
        state = State.STOPPING;
        shutdownReply = new ShutdownReply(envelope.getMessageId(), envelope.getTrace());
        for (var job : List.copyOf(jobs.values())) {
            if (!job.cancelling) {
                job.cancelling = true;
                job.scope.beginSettlement();
                requestCancellation(
                    job,
                    Plugin.JobCancellationReason.JOB_CANCELLATION_REASON_UNSPECIFIED);
            }
        }
        actionExecutor.shutdown();
        finishShutdownIfSettled();
    }

    private void finishShutdownIfSettled() {
        if (state != State.STOPPING || !jobs.isEmpty() || outboundCloseRequested) return;
        var reply = Objects.requireNonNull(shutdownReply, "shutdown reply");
        sender.send(
            reply.messageId(),
            reply.trace(),
            Plugin.PluginEnvelope.newBuilder().setShutdownAcknowledged(
                Plugin.ShutdownAcknowledged.getDefaultInstance()));
        outboundCloseRequested = true;
        sender.closeGracefully();
    }

    private void sendCancellationAcknowledgement(CancelReply reply) {
        sender.send(
            reply.messageId(),
            reply.trace(),
            Plugin.PluginEnvelope.newBuilder().setCancelJobAcknowledged(
                Plugin.CancelJobAcknowledged.newBuilder().setJobId(reply.jobId())));
    }

    private Plugin.JobUpdate terminalUpdate(
        Plugin.StartJobRequest request,
        ActionResult result,
        Throwable error
    ) {
        var update = Plugin.JobUpdate.newBuilder()
            .setJobId(request.getJobId())
            .setProgress(COMPLETED_PROGRESS);
        if (error == null) {
            update.setState(Plugin.JobState.JOB_STATE_SUCCEEDED);
            if (result.result() != null) update.setResult(result.result());
            update.addAllArtifacts(result.artifacts());
        } else {
            update.setState(Plugin.JobState.JOB_STATE_FAILED)
                .setError(Common.ProtocolError.newBuilder()
                    .setCode(Common.ErrorCode.ERROR_CODE_INTERNAL)
                    .setMessage(error.getMessage() == null
                        ? error.toString()
                        : error.getMessage()));
        }
        return update.build();
    }

    private void validateEnvelope(Plugin.PluginEnvelope envelope) {
        if (envelope.getMessageId() == 0
            || Long.compareUnsigned(envelope.getMessageId(), lastHostMessageId) <= 0) {
            throw new IllegalStateException(
                "host message IDs must be nonzero and strictly increasing");
        }
        if (state != State.HOST_HELLO) {
            Sender.Identity identity = sender.identity();
            if (!envelope.getSessionId().equals(identity.sessionId())
                || !envelope.getPluginInstanceId().equals(identity.instanceId())) {
                throw new IllegalStateException(
                    "host envelope belongs to another plugin instance");
            }
        }
        if (!envelope.hasTrace() || envelope.getTrace().getCorrelationId().isEmpty()) {
            throw new IllegalStateException("host omitted correlation context");
        }
        if (maximumCallDepth != 0
            && Integer.toUnsignedLong(envelope.getTrace().getCallDepth())
                > maximumCallDepth) {
            throw new IllegalStateException("host envelope exceeds maximum call depth");
        }
        if (maximumCausalDepth != 0
            && Integer.toUnsignedLong(envelope.getTrace().getCausalDepth())
                > maximumCausalDepth) {
            throw new IllegalStateException("host envelope exceeds maximum causal depth");
        }
        lastHostMessageId = envelope.getMessageId();
    }

    void parentEof() {
        stopAbruptly(
            new IOException("oll parent-liveness pipe reached EOF"),
            false);
    }

    private void fail(Throwable error) { stopAbruptly(error, true); }

    private void stopAbruptly(Throwable error, boolean exceptional) {
        List<ActiveJob> abandoned;
        Sender currentSender;
        Host currentHost;
        synchronized (this) {
            if (state == State.CLOSED) return;
            state = State.CLOSED;
            abandoned = List.copyOf(jobs.values());
            jobs.clear();
            abandoned.forEach(job -> job.scope.close());
            currentSender = sender;
            currentHost = host;
        }
        for (var job : abandoned) {
            Thread invocation = job.invocationThread;
            if (invocation != null) invocation.interrupt();
            Thread.startVirtualThread(() -> job.cancellation.cancel(
                Plugin.JobCancellationReason.JOB_CANCELLATION_REASON_UNSPECIFIED));
        }
        if (currentHost != null) currentHost.close(error);
        actionExecutor.shutdownNow();
        if (currentSender != null) {
            try {
                currentSender.abort(error);
            } catch (RuntimeException ignored) {
                error.addSuppressed(ignored);
            }
        }
        if (exceptional) {
            completion.completeExceptionally(error);
        } else {
            completion.complete(null);
        }
    }

    private void executeBackground(Runnable task) {
        try {
            actionExecutor.execute(task);
        } catch (RejectedExecutionException rejected) {
            Thread.startVirtualThread(task);
        }
    }

    private static Throwable unwrap(Throwable error) {
        if (error instanceof CompletionException completionError
            && completionError.getCause() != null) {
            return completionError.getCause();
        }
        return error;
    }

    private static Throwable merge(Throwable primary, Throwable secondary) {
        if (primary == null) return secondary;
        if (secondary != null && secondary != primary) primary.addSuppressed(secondary);
        return primary;
    }
}
