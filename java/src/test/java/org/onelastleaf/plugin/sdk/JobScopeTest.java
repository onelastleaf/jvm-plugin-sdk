package org.onelastleaf.plugin.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import oll.protocol.Common;
import oll.protocol.Plugin;

final class JobScopeTest {
    @Test
    void settlementCannotOvertakeAnAdmittedJobOutput() throws Exception {
        var stream = new TestClientStream();
        var sender = new Sender(stream, error -> {});
        var scope = new JobScope();
        var settler = new AtomicReference<Thread>();
        var trace = Common.TraceContext.newBuilder()
            .setCorrelationId("00000000-0000-4000-8000-000000000001")
            .build();

        scope.whileOpen(() -> {
            settler.set(Thread.ofPlatform().start(() -> {
                scope.close();
                sender.send(
                    null,
                    trace,
                    Plugin.PluginEnvelope.newBuilder().setJobUpdate(
                        Plugin.JobUpdate.getDefaultInstance()));
            }));
            awaitMonitorContention(settler.get());
            return sender.send(
                null,
                trace,
                Plugin.PluginEnvelope.newBuilder().setLog(
                    Plugin.LogRecord.getDefaultInstance()));
        });
        settler.get().join();

        assertEquals(Plugin.PluginEnvelope.PayloadCase.LOG,
            stream.message(0).getPayloadCase());
        assertEquals(Plugin.PluginEnvelope.PayloadCase.JOB_UPDATE,
            stream.message(1).getPayloadCase());
        assertThrows(IllegalStateException.class, () -> scope.whileOpen(() -> 0));
    }

    private static void awaitMonitorContention(Thread thread) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (thread.isAlive() && thread.getState() != Thread.State.BLOCKED
            && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(Thread.State.BLOCKED, thread.getState());
    }
}
