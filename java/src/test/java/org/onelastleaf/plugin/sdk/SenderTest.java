package org.onelastleaf.plugin.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import oll.protocol.Common;
import oll.protocol.Plugin;

final class SenderTest {
    @Test
    void queuesWritesUntilGrpcIsReadyAndFlushesBeforeHalfClose() {
        var stream = new TestClientStream();
        stream.setReady(false);
        var failure = new CompletableFuture<Throwable>();
        var sender = new Sender(stream, failure::complete);
        sender.identity("session", "instance");

        var written = sender.sendWhenReady(
            null,
            trace("00000000-0000-4000-8000-000000000001"),
            Plugin.PluginEnvelope.newBuilder().setHeartbeat(
                Plugin.Heartbeat.newBuilder().setNonce(42)));
        var closed = sender.closeGracefully();

        assertEquals(0, stream.messageCount());
        assertFalse(written.toCompletableFuture().isDone());
        assertFalse(closed.toCompletableFuture().isDone());

        stream.setReady(true);

        assertEquals(42, stream.message(0).getHeartbeat().getNonce());
        written.toCompletableFuture().join();
        closed.toCompletableFuture().join();
        assertTrue(stream.isCompleted());
        assertFalse(failure.isDone());
    }

    @Test
    void reportsAWriteFailureAndFailsThePendingReceipt() {
        var stream = new TestClientStream();
        stream.failWritesMatching(ignored -> true);
        var failure = new CompletableFuture<Throwable>();
        var sender = new Sender(stream, failure::complete);

        var written = sender.sendWhenReady(
            null,
            trace("00000000-0000-4000-8000-000000000002"),
            Plugin.PluginEnvelope.newBuilder().setHeartbeat(
                Plugin.Heartbeat.getDefaultInstance()));

        assertThrows(
            CompletionException.class,
            () -> written.toCompletableFuture().join());
        assertInstanceOf(IllegalStateException.class, failure.join());
    }

    @Test
    void doesNotLoseAReadyCallbackThatReentersDuringAReadinessProbe() {
        var stream = new TestClientStream();
        var sender = new Sender(stream, error -> {});
        stream.becomeReadyDuringNextProbe();

        var written = sender.sendWhenReady(
            null,
            trace("00000000-0000-4000-8000-000000000003"),
            Plugin.PluginEnvelope.newBuilder().setHeartbeat(
                Plugin.Heartbeat.newBuilder().setNonce(7)));

        written.toCompletableFuture().join();
        assertEquals(7, stream.message(0).getHeartbeat().getNonce());
    }

    @Test
    void doesNotHalfCloseAfterAnAbortRacesTheCurrentWrite() {
        var stream = new TestClientStream();
        var senderReference = new AtomicReference<Sender>();
        var sender = new Sender(stream, error -> {});
        senderReference.set(sender);
        stream.failWritesMatching(envelope -> {
            senderReference.get().abort(new IllegalStateException("aborted"));
            return false;
        });

        sender.send(
            null,
            trace("00000000-0000-4000-8000-000000000004"),
            Plugin.PluginEnvelope.newBuilder().setHeartbeat(
                Plugin.Heartbeat.getDefaultInstance()));

        assertTrue(stream.isCancelled());
        assertFalse(stream.completedWithoutWaiting());
    }

    private static Common.TraceContext trace(String correlationId) {
        return Common.TraceContext.newBuilder().setCorrelationId(correlationId).build();
    }
}
