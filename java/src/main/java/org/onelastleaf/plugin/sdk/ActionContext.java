package org.onelastleaf.plugin.sdk;

import com.google.protobuf.Timestamp;
import oll.protocol.Common;
import oll.protocol.Config;
import oll.protocol.Plugin;
import java.util.List;
import java.util.concurrent.CompletionStage;

public final class ActionContext {
    private final String jobId;
    private final Timestamp deadline;
    private final Common.TraceContext trace;
    private final Host host;
    private final Cancellation cancellation;
    private final long parentCallId;

    ActionContext(
        String jobId,
        Timestamp deadline,
        Common.TraceContext trace,
        Host host,
        Cancellation cancellation,
        long parentCallId
    ) {
        this.jobId = jobId;
        this.deadline = deadline;
        this.trace = trace;
        this.host = host;
        this.cancellation = cancellation;
        this.parentCallId = parentCallId;
    }

    public String jobId() { return jobId; }
    public Timestamp deadline() { return deadline; }
    public Common.TraceContext trace() { return trace; }
    public Host host() { return host; }
    public Cancellation cancellation() { return cancellation; }

    public Common.TraceContext nestedTrace() {
        int depth = Math.addExact(trace.getCallDepth(), 1);
        if (depth > host.maximumCallDepth()) {
            throw new IllegalStateException(
                "host call exceeds the negotiated call-depth limit");
        }
        return trace.toBuilder()
            .setParentCallId(parentCallId)
            .setCallDepth(depth)
            .build();
    }

    public CompletionStage<Plugin.HostCallResponse> hostCall(
        Plugin.HostCallRequest request
    ) {
        return host.call(nestedTrace(), request);
    }

    public CompletionStage<Config.GetConfigResponse> getConfig(Config.ConfigPath path) {
        return host.getConfig(nestedTrace(), path);
    }

    public CompletionStage<Config.GetConfigResponse> getConfig() {
        return getConfig(null);
    }

    public CompletionStage<Config.InvokeConfigFunctionResponse> invokeConfigFunction(
        Config.ConfigFunctionRef function,
        List<Config.ConfigValue> arguments
    ) {
        return host.invokeConfigFunction(nestedTrace(), function, arguments);
    }
}
