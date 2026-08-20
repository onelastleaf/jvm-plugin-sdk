package org.onelastleaf.plugin.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import oll.protocol.Common;
import oll.protocol.Plugin;

final class SessionTest {
    private static final String SESSION_ID = "test-session";
    private static final String INSTANCE_ID = "test-instance";
    private static final String PLUGIN_ID = "org.example.test";
    private static final String JOB_ID = "00000000-0000-4000-8000-000000000011";

    private record Fixture(Session session, TestClientStream stream) {}

    @Test
    void queuesTerminalUpdateBeforeAnIdempotentLateCancellation() {
        var result = new CompletableFuture<ActionResult>();
        var fixture = readySession(result);
        Common.TraceContext jobTrace = trace("00000000-0000-4000-8000-000000000010");

        fixture.session().onNext(startJob(3, jobTrace, JOB_ID));
        assertEquals(Plugin.PluginEnvelope.PayloadCase.JOB_ACCEPTED,
            fixture.stream().message(2).getPayloadCase());

        result.complete(ActionResult.string("done"));
        var terminal = fixture.stream().message(3);
        assertEquals(Plugin.JobState.JOB_STATE_SUCCEEDED,
            terminal.getJobUpdate().getState());

        fixture.session().onNext(cancelJob(4, jobTrace, JOB_ID));
        assertEquals(Plugin.PluginEnvelope.PayloadCase.CANCEL_JOB_ACKNOWLEDGED,
            fixture.stream().message(4).getPayloadCase());

        fixture.session().onNext(heartbeat(5));
        assertEquals(42, fixture.stream().message(5).getHeartbeat().getNonce());
        fixture.session().onError(new IOException("test complete"));
    }

    @Test
    void waitsForAnActiveActionToCeaseBeforeAcknowledgingCancellation() throws Exception {
        var result = new CompletableFuture<ActionResult>();
        var observedContext = new CompletableFuture<ActionContext>();
        var fixture = readySession((context, arguments) -> {
            observedContext.complete(context);
            return result;
        });
        Common.TraceContext jobTrace = trace("00000000-0000-4000-8000-000000000020");

        fixture.session().onNext(startJob(3, jobTrace, JOB_ID));
        fixture.stream().message(2);
        ActionContext context = observedContext.get(5, TimeUnit.SECONDS);
        fixture.session().onNext(cancelJob(4, jobTrace, JOB_ID));

        context.cancellation().future().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(
            Plugin.JobCancellationReason.JOB_CANCELLATION_REASON_USER_REQUEST,
            context.cancellation().reason());
        assertEquals(3, fixture.stream().messageCount());

        result.complete(ActionResult.string("too late"));
        var acknowledged = fixture.stream().message(3);
        assertEquals(Plugin.PluginEnvelope.PayloadCase.CANCEL_JOB_ACKNOWLEDGED,
            acknowledged.getPayloadCase());

        fixture.session().onNext(cancelJob(5, jobTrace, JOB_ID));
        assertEquals(Plugin.PluginEnvelope.PayloadCase.CANCEL_JOB_ACKNOWLEDGED,
            fixture.stream().message(4).getPayloadCase());
        assertFalse(fixture.stream().messages().stream().anyMatch(
            envelope -> envelope.getPayloadCase()
                == Plugin.PluginEnvelope.PayloadCase.JOB_UPDATE));
        fixture.session().onError(new IOException("test complete"));
    }

    @Test
    void convertsANullActionResultIntoATerminalFailure() {
        var fixture = readySession(CompletableFuture.completedFuture(null));
        fixture.session().onNext(startJob(
            3,
            trace("00000000-0000-4000-8000-000000000030"),
            JOB_ID));

        fixture.stream().message(2);
        var terminal = fixture.stream().message(3).getJobUpdate();
        assertEquals(Plugin.JobState.JOB_STATE_FAILED, terminal.getState());
        assertTrue(terminal.getError().getMessage().contains("null ActionResult"));
        fixture.session().onError(new IOException("test complete"));
    }

    @Test
    void convertsACompletionObserverRegistrationFailureIntoATerminalFailure() {
        var fixture = readySession(new CompletableFuture<ActionResult>() {
            @Override
            public CompletableFuture<ActionResult> whenComplete(
                java.util.function.BiConsumer<? super ActionResult, ? super Throwable> action
            ) {
                throw new IllegalStateException("cannot observe this stage");
            }
        });
        fixture.session().onNext(startJob(
            3,
            trace("00000000-0000-4000-8000-000000000031"),
            JOB_ID));

        fixture.stream().message(2);
        var terminal = fixture.stream().message(3).getJobUpdate();
        assertEquals(Plugin.JobState.JOB_STATE_FAILED, terminal.getState());
        assertTrue(terminal.getError().getMessage().contains("cannot observe this stage"));
        fixture.session().onError(new IOException("test complete"));
    }

    @Test
    void settlesAnActiveJobWithoutMutatingTheJobMapDuringShutdown() {
        var observedContext = new CompletableFuture<ActionContext>();
        var fixture = readySession((context, arguments) -> {
            observedContext.complete(context);
            return context.cancellation().future().thenApply(
                ignored -> new ActionResult(null, List.of()));
        });
        fixture.session().onNext(startJob(
            3,
            trace("00000000-0000-4000-8000-000000000040"),
            JOB_ID));
        fixture.stream().message(2);
        observedContext.join();

        fixture.session().onNext(shutdown(4));

        assertEquals(Plugin.PluginEnvelope.PayloadCase.SHUTDOWN_ACKNOWLEDGED,
            fixture.stream().message(3).getPayloadCase());
        assertTrue(fixture.stream().isCompleted());
        fixture.session().onCompleted();
        fixture.session().completion().toCompletableFuture().join();
    }

    @Test
    void acknowledgesShutdownOnlyAfterAnActiveActionHasStopped() {
        var result = new CompletableFuture<ActionResult>();
        var observedContext = new CompletableFuture<ActionContext>();
        var fixture = readySession((context, arguments) -> {
            observedContext.complete(context);
            return result;
        });
        fixture.session().onNext(startJob(
            3,
            trace("00000000-0000-4000-8000-000000000041"),
            JOB_ID));
        fixture.stream().message(2);
        observedContext.join();

        fixture.session().onNext(shutdown(4));

        assertEquals(3, fixture.stream().messageCount());
        result.complete(ActionResult.string("stopped"));
        assertEquals(Plugin.PluginEnvelope.PayloadCase.SHUTDOWN_ACKNOWLEDGED,
            fixture.stream().message(3).getPayloadCase());
        assertTrue(fixture.stream().isCompleted());

        fixture.session().onCompleted();
        fixture.session().completion().toCompletableFuture().join();
    }

    @Test
    void parentEofCompletesPromptlyWithAnActiveJob() throws Exception {
        var result = new CompletableFuture<ActionResult>();
        var observedContext = new CompletableFuture<ActionContext>();
        var fixture = readySession((context, arguments) -> {
            observedContext.complete(context);
            return result;
        });
        fixture.session().onNext(startJob(
            3,
            trace("00000000-0000-4000-8000-000000000050"),
            JOB_ID));
        fixture.stream().message(2);
        ActionContext context = observedContext.get(5, TimeUnit.SECONDS);

        fixture.session().parentEof();

        fixture.session().completion().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(fixture.stream().isCancelled());
        context.cancellation().future().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void aTerminalWriteFailureFailsTheSessionInsteadOfLosingTheJob() {
        var result = new CompletableFuture<ActionResult>();
        var fixture = readySession(result);
        fixture.stream().failWritesMatching(envelope ->
            envelope.getPayloadCase() == Plugin.PluginEnvelope.PayloadCase.JOB_UPDATE);
        fixture.session().onNext(startJob(
            3,
            trace("00000000-0000-4000-8000-000000000060"),
            JOB_ID));
        fixture.stream().message(2);

        result.complete(ActionResult.string("unwritable"));

        assertThrows(
            CompletionException.class,
            () -> fixture.session().completion().toCompletableFuture().join());
        assertTrue(fixture.stream().isCancelled());
    }

    @Test
    void treatsUnsignedTraceDepthsAboveTheNegotiatedLimitsAsInvalid() {
        assertRejectsTraceDepth(trace("00000000-0000-4000-8000-000000000061")
            .toBuilder()
            .setCallDepth(-1)
            .build());
        assertRejectsTraceDepth(trace("00000000-0000-4000-8000-000000000062")
            .toBuilder()
            .setCausalDepth(-1)
            .build());
    }

    @Test
    void anUnknownCancellationDoesNotReserveTheJobIdForever() {
        var result = new CompletableFuture<ActionResult>();
        var fixture = readySession(result);
        var jobTrace = trace("00000000-0000-4000-8000-000000000063");

        fixture.session().onNext(cancelJob(3, jobTrace, JOB_ID));
        assertEquals(Plugin.PluginEnvelope.PayloadCase.CANCEL_JOB_ACKNOWLEDGED,
            fixture.stream().message(2).getPayloadCase());

        fixture.session().onNext(startJob(4, jobTrace, JOB_ID));
        assertEquals(Plugin.PluginEnvelope.PayloadCase.JOB_ACCEPTED,
            fixture.stream().message(3).getPayloadCase());
        result.complete(ActionResult.string("started"));
        assertEquals(Plugin.JobState.JOB_STATE_SUCCEEDED,
            fixture.stream().message(4).getJobUpdate().getState());
        fixture.session().onError(new IOException("test complete"));
    }

    private static Fixture readySession(CompletableFuture<ActionResult> result) {
        return readySession((context, arguments) -> result);
    }

    private static Fixture readySession(
        java.util.function.BiFunction<
            ActionContext,
            List<String>,
            ? extends java.util.concurrent.CompletionStage<ActionResult>> handler
    ) {
        var action = new org.onelastleaf.plugin.sdk.Plugin.RegisteredAction(
            "test action",
            handler);
        var session = new Session(PLUGIN_ID, "0.1.0", Map.of("test", action));
        var stream = new TestClientStream();
        session.beforeStart(stream);
        Common.TraceContext handshake = trace("00000000-0000-4000-8000-000000000001");
        session.onNext(hostHello(1, handshake));
        assertEquals(Plugin.PluginEnvelope.PayloadCase.PLUGIN_HELLO,
            stream.message(0).getPayloadCase());
        session.onNext(envelope(2, handshake)
            .setReady(Plugin.SessionReady.getDefaultInstance())
            .build());
        assertEquals(Plugin.PluginEnvelope.PayloadCase.READY,
            stream.message(1).getPayloadCase());
        return new Fixture(session, stream);
    }

    private static void assertRejectsTraceDepth(Common.TraceContext invalidTrace) {
        var fixture = readySession(CompletableFuture.completedFuture(
            ActionResult.string("unused")));

        fixture.session().onNext(envelope(3, invalidTrace)
            .setHeartbeat(Plugin.Heartbeat.getDefaultInstance())
            .build());

        assertThrows(
            CompletionException.class,
            () -> fixture.session().completion().toCompletableFuture().join());
        assertTrue(fixture.stream().isCancelled());
    }

    private static Plugin.PluginEnvelope hostHello(
        long messageId,
        Common.TraceContext trace
    ) {
        return envelope(messageId, trace)
            .setHostHello(Plugin.HostHello.newBuilder()
                .setNode(Common.NodeIdentity.newBuilder()
                    .setNodeId(Common.NodeId.newBuilder()
                        .setValue("00000000-0000-4000-8000-000000000002"))
                    .setNodeName(Common.NodeName.newBuilder().setValue("test-node")))
                .setMaximumCallDepth(8)
                .setMaximumCausalDepth(8)
                .setMaximumArtifactChunkBytes(64 * 1024)
                .setPluginId(Common.PluginId.newBuilder().setValue(PLUGIN_ID))
                .setPluginName(Common.PluginName.newBuilder().setValue("test-plugin")))
            .build();
    }

    private static Plugin.PluginEnvelope startJob(
        long messageId,
        Common.TraceContext trace,
        String jobId
    ) {
        return envelope(messageId, trace)
            .setStartJob(Plugin.StartJobRequest.newBuilder()
                .setJobId(Common.PluginJobId.newBuilder().setValue(jobId))
                .setAction(Plugin.ActionInvocation.newBuilder().setAction("test")))
            .build();
    }

    private static Plugin.PluginEnvelope cancelJob(
        long messageId,
        Common.TraceContext trace,
        String jobId
    ) {
        return envelope(messageId, trace)
            .setCancelJob(Plugin.CancelJobRequest.newBuilder()
                .setJobId(Common.PluginJobId.newBuilder().setValue(jobId))
                .setReason(Plugin.JobCancellationReason.JOB_CANCELLATION_REASON_USER_REQUEST))
            .build();
    }

    private static Plugin.PluginEnvelope heartbeat(long messageId) {
        return envelope(
            messageId,
            trace("00000000-0000-4000-8000-000000000070"))
            .setHeartbeat(Plugin.Heartbeat.newBuilder().setNonce(42))
            .build();
    }

    private static Plugin.PluginEnvelope shutdown(long messageId) {
        return envelope(
            messageId,
            trace("00000000-0000-4000-8000-000000000080"))
            .setShutdown(Plugin.ShutdownRequest.newBuilder().setReason("test complete"))
            .build();
    }

    private static Plugin.PluginEnvelope.Builder envelope(
        long messageId,
        Common.TraceContext trace
    ) {
        return Plugin.PluginEnvelope.newBuilder()
            .setMessageId(messageId)
            .setSessionId(SESSION_ID)
            .setPluginInstanceId(INSTANCE_ID)
            .setTrace(trace);
    }

    private static Common.TraceContext trace(String correlationId) {
        return Common.TraceContext.newBuilder().setCorrelationId(correlationId).build();
    }
}
