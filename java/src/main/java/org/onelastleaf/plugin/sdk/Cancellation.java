package org.onelastleaf.plugin.sdk;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Cancellation {
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final CompletableFuture<Void> signal = new CompletableFuture<>();

    public boolean isCancelled() { return cancelled.get(); }
    public CompletableFuture<Void> future() { return signal; }

    void cancel() {
        cancelled.set(true);
        signal.complete(null);
    }
}
