package org.onelastleaf.plugin.sdk;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import oll.protocol.Plugin;

/**
 * Cooperative cancellation state for one action.
 *
 * <p>Handlers should stop promptly when {@link #future()} completes or when
 * their invocation thread is interrupted. The first cancellation reason wins.
 * Repeated cancellation requests neither replace the reason nor complete a new
 * signal.
 *
 * <p>This class is thread-safe. Its state can be inspected from asynchronous
 * continuations started by the action handler.
 *
 * @since 0.1.0
 */
public final class Cancellation {
    private final AtomicReference<Plugin.JobCancellationReason> reason =
        new AtomicReference<>();
    private final CompletableFuture<Void> signal = new CompletableFuture<>();

    Cancellation() {}

    /**
     * Returns whether cancellation has been requested.
     *
     * @return {@code true} after the first cancellation request
     */
    public boolean isCancelled() { return reason.get() != null; }

    /**
     * Returns the host reason, or {@code JOB_CANCELLATION_REASON_UNSPECIFIED}
     * before cancellation and for process-scoped shutdown.
     *
     * <p>Once this method returns a specified reason, subsequent calls return
     * the same value.
     *
     * @return the first observed cancellation reason
     */
    public Plugin.JobCancellationReason reason() {
        return Objects.requireNonNullElse(
            reason.get(),
            Plugin.JobCancellationReason.JOB_CANCELLATION_REASON_UNSPECIFIED);
    }

    /**
     * Completes when cancellation is requested.
     *
     * <p>The returned stage is read-only; completing or cancelling a
     * {@code CompletableFuture} obtained from it does not mutate this signal.
     * The stage completes normally and carries no value; query {@link #reason()}
     * for the reason.
     *
     * @return a read-only cancellation stage
     */
    public CompletionStage<Void> future() { return signal.minimalCompletionStage(); }

    void cancel(Plugin.JobCancellationReason cancellationReason) {
        Objects.requireNonNull(cancellationReason, "cancellationReason");
        if (reason.compareAndSet(null, cancellationReason)) signal.complete(null);
    }
}
