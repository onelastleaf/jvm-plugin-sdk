package org.onelastleaf.plugin.sdk;

import io.grpc.stub.ClientCallStreamObserver;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import oll.protocol.Common;
import oll.protocol.Plugin;

final class Sender {
    record Identity(String sessionId, String instanceId) {}

    private record PendingWrite(
        Plugin.PluginEnvelope envelope,
        CompletableFuture<Void> written
    ) {}

    private record Enqueued(long messageId, CompletionStage<Void> written) {}

    private final ClientCallStreamObserver<Plugin.PluginEnvelope> output;
    private final Consumer<Throwable> failureSink;
    private final ArrayDeque<PendingWrite> writes = new ArrayDeque<>();
    private final CompletableFuture<Void> outboundClosed = new CompletableFuture<>();
    private volatile Identity identity = new Identity("", "");
    private long nextMessageId = 1;
    private boolean messageIdsExhausted;
    private boolean closeRequested;
    private boolean terminated;
    private boolean draining;
    private long readinessVersion;

    Sender(
        ClientCallStreamObserver<Plugin.PluginEnvelope> output,
        Consumer<Throwable> failureSink
    ) {
        this.output = Objects.requireNonNull(output, "output");
        this.failureSink = Objects.requireNonNull(failureSink, "failureSink");
        output.setOnReadyHandler(this::onReady);
    }

    void identity(String sessionId, String instanceId) {
        identity = new Identity(
            Objects.requireNonNull(sessionId, "sessionId"),
            Objects.requireNonNull(instanceId, "instanceId"));
    }

    Identity identity() { return identity; }

    long send(
        Long replyTo,
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope
    ) {
        return enqueue(replyTo, trace, envelope, ignored -> {}).messageId();
    }

    long send(
        Long replyTo,
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope,
        LongConsumer beforeWrite
    ) {
        return enqueue(replyTo, trace, envelope, beforeWrite).messageId();
    }

    CompletionStage<Void> sendWhenReady(
        Long replyTo,
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope
    ) {
        return enqueue(replyTo, trace, envelope, ignored -> {}).written();
    }

    CompletionStage<Void> closeGracefully() {
        synchronized (this) {
            if (terminated || closeRequested) return outboundClosed.minimalCompletionStage();
            closeRequested = true;
        }
        drain();
        return outboundClosed.minimalCompletionStage();
    }

    void abort(Throwable error) {
        Objects.requireNonNull(error, "error");
        List<CompletableFuture<Void>> abandoned;
        synchronized (this) {
            if (terminated) return;
            terminated = true;
            closeRequested = true;
            abandoned = abandonWrites();
        }
        abandoned.forEach(write -> write.completeExceptionally(error));
        outboundClosed.completeExceptionally(error);
        output.cancel("plugin session stopped", error);
    }

    private Enqueued enqueue(
        Long replyTo,
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope,
        LongConsumer beforeWrite
    ) {
        Objects.requireNonNull(trace, "trace");
        Objects.requireNonNull(envelope, "envelope");
        Objects.requireNonNull(beforeWrite, "beforeWrite");
        Enqueued enqueued;
        synchronized (this) {
            if (closeRequested || terminated) {
                throw new IllegalStateException("plugin output stream is closed");
            }
            if (messageIdsExhausted) {
                throw new IllegalStateException("plugin exhausted message IDs");
            }
            long messageId = nextMessageId;
            if (messageId == -1L) {
                messageIdsExhausted = true;
            } else {
                nextMessageId++;
            }
            beforeWrite.accept(messageId);
            Identity currentIdentity = identity;
            envelope.setMessageId(messageId)
                .setSessionId(currentIdentity.sessionId())
                .setPluginInstanceId(currentIdentity.instanceId())
                .setTrace(trace);
            if (replyTo != null) envelope.setReplyTo(replyTo);
            var written = new CompletableFuture<Void>();
            writes.addLast(new PendingWrite(envelope.build(), written));
            enqueued = new Enqueued(messageId, written.minimalCompletionStage());
        }
        drain();
        return enqueued;
    }

    private void drain() {
        synchronized (this) {
            if (draining || terminated) return;
            draining = true;
        }

        PendingWrite current = null;
        try {
            while (true) {
                PendingWrite write;
                boolean complete;
                boolean retry;
                synchronized (this) {
                    if (terminated) {
                        draining = false;
                        return;
                    }
                    long observedReadiness = readinessVersion;
                    write = output.isReady() ? writes.pollFirst() : null;
                    complete = write == null && writes.isEmpty() && closeRequested;
                    retry = write == null
                        && !complete
                        && !writes.isEmpty()
                        && readinessVersion != observedReadiness;
                    if (write == null) {
                        if (complete) terminated = true;
                        if (!retry) draining = false;
                    }
                }
                if (retry) continue;
                if (write == null) {
                    if (complete) {
                        output.onCompleted();
                        outboundClosed.complete(null);
                    }
                    return;
                }
                current = write;
                output.onNext(write.envelope());
                write.written().complete(null);
                current = null;
            }
        } catch (RuntimeException error) {
            if (current != null) current.written().completeExceptionally(error);
            failDrain(error);
        } catch (Error error) {
            if (current != null) current.written().completeExceptionally(error);
            failDrain(error);
            throw error;
        }
    }

    private void onReady() {
        synchronized (this) {
            readinessVersion++;
        }
        drain();
    }

    private void failDrain(Throwable error) {
        List<CompletableFuture<Void>> abandoned;
        synchronized (this) {
            if (terminated && outboundClosed.isDone()) return;
            terminated = true;
            closeRequested = true;
            draining = false;
            abandoned = abandonWrites();
        }
        abandoned.forEach(write -> write.completeExceptionally(error));
        outboundClosed.completeExceptionally(error);
        try {
            output.cancel("plugin output stream failed", error);
        } catch (RuntimeException cancelError) {
            error.addSuppressed(cancelError);
        }
        failureSink.accept(error);
    }

    private List<CompletableFuture<Void>> abandonWrites() {
        var abandoned = new ArrayList<CompletableFuture<Void>>(writes.size());
        while (!writes.isEmpty()) abandoned.add(writes.removeFirst().written());
        return abandoned;
    }
}
