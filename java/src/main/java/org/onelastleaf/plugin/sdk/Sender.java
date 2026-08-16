package org.onelastleaf.plugin.sdk;

import io.grpc.stub.StreamObserver;
import java.util.function.LongConsumer;
import oll.protocol.Common;
import oll.protocol.Plugin;

final class Sender {
    private final StreamObserver<Plugin.PluginEnvelope> output;
    private long nextMessageId = 1;
    private volatile String sessionId = "";
    private volatile String instanceId = "";

    Sender(StreamObserver<Plugin.PluginEnvelope> output) { this.output = output; }

    void identity(String sessionId, String instanceId) {
        this.sessionId = sessionId;
        this.instanceId = instanceId;
    }

    String sessionId() { return sessionId; }
    String instanceId() { return instanceId; }

    synchronized long send(
        Long replyTo,
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope
    ) {
        return send(replyTo, trace, envelope, ignored -> {});
    }

    synchronized long send(
        Long replyTo,
        Common.TraceContext trace,
        Plugin.PluginEnvelope.Builder envelope,
        LongConsumer beforeWrite
    ) {
        if (nextMessageId == -1L) {
            throw new IllegalStateException("plugin exhausted message IDs");
        }
        long id = nextMessageId++;
        beforeWrite.accept(id);
        envelope.setMessageId(id)
            .setSessionId(sessionId)
            .setPluginInstanceId(instanceId)
            .setTrace(trace);
        if (replyTo != null) envelope.setReplyTo(replyTo);
        output.onNext(envelope.build());
        return id;
    }

    synchronized void complete() { output.onCompleted(); }
}
