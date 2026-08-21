package org.onelastleaf.plugin.sdk;

import com.google.protobuf.Timestamp;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import oll.protocol.Common;
import oll.protocol.Config;
import oll.protocol.Plugin;

/**
 * Job-scoped view of host capabilities supplied to an action handler.
 *
 * <p>The context becomes inactive when the action completes or cancellation is
 * requested. Calls made after that point fail instead of emitting output for a
 * settled job. Do not retain a context after the handler's returned stage has
 * completed.
 *
 * <p>Host calls are asynchronous and preserve the job's trace context. The SDK
 * assigns the nested call information required by the protocol; callers provide
 * only the capability request. A host rejection completes the returned stage
 * exceptionally with {@link HostException}.
 *
 * @since 0.1.0
 */
public final class ActionContext {
    private final String jobId;
    private final Timestamp deadline;
    private final Common.TraceContext trace;
    private final Host host;
    private final Cancellation cancellation;
    private final JobScope scope;
    private final long parentCallId;

    ActionContext(
        String jobId,
        Timestamp deadline,
        Common.TraceContext trace,
        Host host,
        Cancellation cancellation,
        JobScope scope,
        long parentCallId
    ) {
        this.jobId = jobId;
        this.deadline = deadline;
        this.trace = trace;
        this.host = host;
        this.cancellation = cancellation;
        this.scope = scope;
        this.parentCallId = parentCallId;
    }

    /**
     * Returns this action's immutable JobId.
     *
     * <p>The identifier remains stable for the lifetime of the context and is
     * suitable for correlating plugin-owned work with the host job.
     *
     * @return the canonical UUID-v4 JobId
     */
    public String jobId() { return jobId; }

    /**
     * Returns the host deadline when one was supplied.
     *
     * <p>The cancellation signal remains authoritative: reaching this timestamp
     * does not by itself mutate the context until {@code oll} requests
     * cancellation.
     *
     * @return the optional job deadline
     */
    public Optional<Timestamp> deadline() { return Optional.ofNullable(deadline); }

    /**
     * Returns the root trace context assigned to this job.
     *
     * <p>Host-capability methods derive their own nested trace from this value;
     * callers must not construct a replacement trace for those methods.
     *
     * @return the immutable job trace context
     */
    public Common.TraceContext trace() { return trace; }

    /**
     * Returns the cooperative cancellation signal for this job.
     *
     * <p>Handlers should observe both this value and thread interruption. See
     * {@link Cancellation} for the ordering and reason semantics.
     *
     * @return this job's cancellation state
     */
    public Cancellation cancellation() { return cancellation; }

    /**
     * Invokes one raw host capability with a correctly nested trace context.
     *
     * <p>The returned stage completes exceptionally with {@link HostException}
     * when the host returns either a capability error or a protocol error. It
     * also fails if the job settles before the response arrives.
     *
     * @param request the generated protobuf host request
     * @return the asynchronous host response
     * @throws NullPointerException if {@code request} is {@code null}
     * @throws IllegalStateException if the job no longer accepts work or the
     *     negotiated call-depth limit would be exceeded
     */
    public CompletionStage<Plugin.HostCallResponse> hostCall(
        Plugin.HostCallRequest request
    ) {
        return host.call(scope, nestedTrace(), request);
    }

    /**
     * Reads the root of the plugin's authoritative configuration.
     *
     * <p>Configuration is evaluated by {@code oll} when this method is called;
     * the SDK does not cache or independently load it. The returned stage has
     * the same exceptional-completion behavior as {@link #hostCall}.
     *
     * @return the asynchronously evaluated configuration
     * @throws IllegalStateException if the job no longer accepts work or the
     *     negotiated call-depth limit would be exceeded
     */
    public CompletionStage<Config.GetConfigResponse> getConfig() {
        return getConfig(null);
    }

    /**
     * Reads one path from the plugin configuration.
     *
     * <p>Configuration is evaluated by {@code oll} when this method is called.
     * The returned stage has the same exceptional-completion behavior as
     * {@link #hostCall}.
     *
     * @param path the path to read, or {@code null} for the root
     * @return the asynchronously evaluated configuration
     * @throws IllegalStateException if the job no longer accepts work or the
     *     negotiated call-depth limit would be exceeded
     */
    public CompletionStage<Config.GetConfigResponse> getConfig(Config.ConfigPath path) {
        return host.getConfig(scope, nestedTrace(), path);
    }

    /**
     * Invokes a configuration function retained by oll.
     *
     * <p>The function reference is valid only in its originating host session.
     * Arguments retain their list order. The returned stage has the same
     * exceptional-completion behavior as {@link #hostCall}.
     *
     * @param function the session-bound function reference returned by oll
     * @param arguments the ordered function arguments
     * @return the asynchronous function response
     * @throws NullPointerException if the function, argument list, or any
     *     argument is {@code null}
     * @throws IllegalStateException if the job no longer accepts work or the
     *     negotiated call-depth limit would be exceeded
     */
    public CompletionStage<Config.InvokeConfigFunctionResponse> invokeConfigFunction(
        Config.ConfigFunctionRef function,
        List<Config.ConfigValue> arguments
    ) {
        return host.invokeConfigFunction(scope, nestedTrace(), function, arguments);
    }

    /**
     * Emits one structured, job-correlated log record.
     *
     * <p>The record is admitted synchronously into the ordered session sender;
     * this method does not wait for network delivery. The fields map is copied
     * before the method returns.
     *
     * @param level the log severity
     * @param target the structured logging target
     * @param message the human-readable message
     * @param fields additional structured fields
     * @throws NullPointerException if any argument, field key, or field value
     *     is {@code null}
     * @throws IllegalStateException if the job no longer accepts output
     */
    public void log(
        Common.LogLevel level,
        String target,
        String message,
        Map<String, Config.ConfigValue> fields
    ) {
        host.log(scope, trace, level, target, message, fields);
    }

    /**
     * Streams a file to oll and returns its acknowledged descriptor.
     *
     * <p>The SDK generates a version-4 artifact ID and verifies the file before
     * and during transfer. The file is read once to calculate its size and
     * SHA-256 digest, then again for transfer; changing it between or during
     * those reads fails the operation. Completion means {@code oll} has stored
     * and acknowledged the artifact.
     *
     * <p>The returned stage completes exceptionally if the source cannot be
     * read, the job is cancelled, the file changes, or the host rejects the
     * transfer.
     *
     * @param source the file to stream
     * @param fileName the nonempty output name shown to the user, encoded in at
     *     most 255 UTF-8 bytes and containing no slash or NUL character
     * @param mediaType the nonempty media type
     * @return the descriptor after oll has stored the artifact
     * @throws NullPointerException if any argument is {@code null}
     * @throws IllegalArgumentException if the file name or media type is invalid
     * @throws IllegalStateException if the job no longer accepts work
     */
    public CompletionStage<Plugin.ArtifactDescriptor> storeArtifact(
        Path source,
        String fileName,
        String mediaType
    ) {
        var artifactId = Common.PluginArtifactId.newBuilder()
            .setValue(UUID.randomUUID().toString())
            .build();
        return storeArtifact(artifactId, source, fileName, mediaType);
    }

    /**
     * Streams a file with a caller-supplied version-4 artifact ID.
     *
     * <p>This overload is useful when an external operation already owns the
     * artifact identity. It otherwise has the same validation, two-pass file
     * verification, cancellation, and completion semantics as {@link
     * #storeArtifact(Path, String, String)}.
     *
     * @param artifactId the caller-owned canonical UUID-v4 artifact ID
     * @param source the file to stream
     * @param fileName the nonempty output name shown to the user, encoded in at
     *     most 255 UTF-8 bytes and containing no slash or NUL character
     * @param mediaType the nonempty media type
     * @return the descriptor after oll has stored the artifact
     * @throws NullPointerException if any argument is {@code null}
     * @throws IllegalArgumentException if the artifact ID, file name, or media
     *     type is invalid
     * @throws IllegalStateException if the job no longer accepts work
     */
    public CompletionStage<Plugin.ArtifactDescriptor> storeArtifact(
        Common.PluginArtifactId artifactId,
        Path source,
        String fileName,
        String mediaType
    ) {
        return host.storeArtifact(
            scope,
            cancellation,
            trace,
            jobId,
            artifactId,
            source,
            fileName,
            mediaType);
    }

    private Common.TraceContext nestedTrace() {
        scope.requireOpen();
        long depth = Integer.toUnsignedLong(trace.getCallDepth()) + 1;
        if (depth > host.maximumCallDepth()) {
            throw new IllegalStateException(
                "host call exceeds the negotiated call-depth limit");
        }
        return trace.toBuilder()
            .setParentCallId(parentCallId)
            .setCallDepth((int) depth)
            .build();
    }
}
