package org.onelastleaf.plugin.sdk;

import io.grpc.stub.ClientCallStreamObserver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import oll.protocol.Plugin;

final class TestClientStream extends ClientCallStreamObserver<Plugin.PluginEnvelope> {
    private static final Duration WAIT = Duration.ofSeconds(5);

    private final ArrayList<Plugin.PluginEnvelope> messages = new ArrayList<>();
    private Runnable onReady = () -> {};
    private Predicate<Plugin.PluginEnvelope> failure = ignored -> false;
    private boolean ready = true;
    private boolean becomeReadyDuringNextProbe;
    private boolean completed;
    private boolean cancelled;
    private Throwable cancellationCause;

    @Override
    public synchronized void onNext(Plugin.PluginEnvelope envelope) {
        if (failure.test(envelope)) throw new IllegalStateException("injected write failure");
        messages.add(envelope);
        notifyAll();
    }

    @Override
    public synchronized void onError(Throwable error) {
        cancelled = true;
        cancellationCause = error;
        notifyAll();
    }

    @Override
    public synchronized void onCompleted() {
        completed = true;
        notifyAll();
    }

    @Override
    public boolean isReady() {
        Runnable handler;
        synchronized (this) {
            if (!becomeReadyDuringNextProbe) return ready;
            becomeReadyDuringNextProbe = false;
            ready = true;
            handler = onReady;
        }
        handler.run();
        return false;
    }

    @Override
    public synchronized void setOnReadyHandler(Runnable handler) { onReady = handler; }

    @Override public void disableAutoInboundFlowControl() {}
    @Override public void request(int count) {}
    @Override public void setMessageCompression(boolean enabled) {}

    @Override
    public synchronized void cancel(String message, Throwable cause) {
        cancelled = true;
        cancellationCause = cause;
        notifyAll();
    }

    void setReady(boolean value) {
        Runnable handler;
        synchronized (this) {
            ready = value;
            handler = onReady;
        }
        if (value) handler.run();
    }

    synchronized void becomeReadyDuringNextProbe() {
        ready = false;
        becomeReadyDuringNextProbe = true;
    }

    synchronized void failWritesMatching(Predicate<Plugin.PluginEnvelope> predicate) {
        failure = predicate;
    }

    synchronized Plugin.PluginEnvelope message(int index) {
        await(() -> messages.size() > index, "message " + index);
        return messages.get(index);
    }

    synchronized List<Plugin.PluginEnvelope> messages() { return List.copyOf(messages); }

    synchronized int messageCount() { return messages.size(); }

    synchronized boolean isCompleted() {
        await(() -> completed, "outbound completion");
        return completed;
    }

    synchronized boolean completedWithoutWaiting() { return completed; }

    synchronized boolean isCancelled() {
        await(() -> cancelled, "outbound cancellation");
        return cancelled;
    }

    synchronized Throwable cancellationCause() { return cancellationCause; }

    private void await(java.util.function.BooleanSupplier condition, String description) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new AssertionError("timed out waiting for " + description);
            try {
                long millis = Math.max(1, Duration.ofNanos(remaining).toMillis());
                wait(millis);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for " + description, error);
            }
        }
    }
}
