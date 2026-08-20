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
 * Job-scoped capabilities supplied to an action handler.
 *
 * <p>The context becomes inactive when the action completes or cancellation is
 * requested. Calls made after that point fail instead of emitting output for a
 * settled job.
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
     * @return the canonical UUID-v4 JobId
     */
    public String jobId() { return jobId; }

    /**
     * Returns the host deadline when one was supplied.
     *
     * @return the optional job deadline
     */
    public Optional<Timestamp> deadline() { return Optional.ofNullable(deadline); }

    /**
     * Returns the root trace context assigned to this job.
     *
     * @return the immutable job trace context
     */
    public Common.TraceContext trace() { return trace; }

    /**
     * Returns the cooperative cancellation signal for this job.
     *
     * @return this job's cancellation state
     */
    public Cancellation cancellation() { return cancellation; }

    /**
     * Invokes one raw host capability with a correctly nested trace context.
     *
     * @param request the generated protobuf host request
     * @return the asynchronous host response
     */
    public CompletionStage<Plugin.HostCallResponse> hostCall(
        Plugin.HostCallRequest request
    ) {
        return host.call(scope, nestedTrace(), request);
    }

    /**
     * Reads the root plugin configuration.
     *
     * @return the asynchronously evaluated configuration
     */
    public CompletionStage<Config.GetConfigResponse> getConfig() {
        return getConfig(null);
    }

    /**
     * Reads one path from the plugin configuration.
     *
     * @param path the path to read, or {@code null} for the root
     * @return the asynchronously evaluated configuration
     */
    public CompletionStage<Config.GetConfigResponse> getConfig(Config.ConfigPath path) {
        return host.getConfig(scope, nestedTrace(), path);
    }

    /**
     * Invokes a configuration function retained by oll.
     *
     * @param function the session-bound function reference returned by oll
     * @param arguments the ordered function arguments
     * @return the asynchronous function response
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
     * @param level the log severity
     * @param target the structured logging target
     * @param message the human-readable message
     * @param fields additional structured fields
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
     * and during transfer.
     *
     * @param source the file to stream
     * @param fileName the safe output basename shown to the user
     * @param mediaType the nonempty media type
     * @return the descriptor after oll has stored the artifact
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
     * artifact identity.
     *
     * @param artifactId the caller-owned canonical UUID-v4 artifact ID
     * @param source the file to stream
     * @param fileName the safe output basename shown to the user
     * @param mediaType the nonempty media type
     * @return the descriptor after oll has stored the artifact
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
