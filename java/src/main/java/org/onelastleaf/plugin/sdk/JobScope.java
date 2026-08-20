package org.onelastleaf.plugin.sdk;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import oll.protocol.Common;
import oll.protocol.Plugin;

/**
 * Serializes job output admission with cancellation and keeps terminal
 * settlement behind every artifact operation already admitted for the job.
 */
final class JobScope {
    private enum State { OPEN, SETTLING, CLOSED }

    private final HashMap<Common.PluginArtifactId, Plugin.ArtifactDescriptor>
        storedArtifacts = new HashMap<>();
    private State state = State.OPEN;
    private int activeArtifactOperations;
    private Throwable artifactFailure;
    private CompletableFuture<Void> artifactsSettled = CompletableFuture.completedFuture(null);

    synchronized boolean isOpen() { return state == State.OPEN; }

    synchronized boolean isSettling() { return state != State.CLOSED; }

    synchronized void requireOpen() {
        if (!isOpen()) throw new IllegalStateException("job is no longer active");
    }

    synchronized <T> T whileOpen(Supplier<T> operation) {
        requireOpen();
        return operation.get();
    }

    synchronized <T> T whileSettling(Supplier<T> operation) {
        if (!isSettling()) throw new IllegalStateException("job is no longer settling");
        return operation.get();
    }

    synchronized void beginArtifactOperation() {
        requireOpen();
        if (activeArtifactOperations++ == 0) {
            artifactFailure = null;
            artifactsSettled = new CompletableFuture<>();
        }
    }

    void finishArtifactOperation(Throwable failure) {
        CompletableFuture<Void> settled = null;
        Throwable outcome = null;
        synchronized (this) {
            if (activeArtifactOperations <= 0) {
                throw new IllegalStateException("artifact operation was not active");
            }
            if (failure != null) {
                if (artifactFailure == null) artifactFailure = failure;
                else if (artifactFailure != failure) artifactFailure.addSuppressed(failure);
            }
            if (--activeArtifactOperations == 0) {
                settled = artifactsSettled;
                outcome = artifactFailure;
            }
        }
        if (settled != null) {
            if (outcome == null) settled.complete(null);
            else settled.completeExceptionally(outcome);
        }
    }

    synchronized CompletionStage<Void> beginSettlement() {
        if (state == State.OPEN) state = State.SETTLING;
        return artifactsSettled.minimalCompletionStage();
    }

    synchronized void close() { state = State.CLOSED; }

    synchronized void recordStored(Plugin.ArtifactDescriptor artifact) {
        requireOpen();
        storedArtifacts.put(artifact.getArtifactId(), artifact);
    }

    synchronized void validateResultArtifacts(List<Plugin.ArtifactDescriptor> artifacts) {
        var identities = new HashSet<Common.PluginArtifactId>();
        for (var artifact : artifacts) {
            if (!identities.add(artifact.getArtifactId())
                || !artifact.equals(storedArtifacts.get(artifact.getArtifactId()))) {
                throw new IllegalArgumentException(
                    "job result names an artifact that oll has not acknowledged");
            }
        }
    }
}
