package org.onelastleaf.plugin.sdk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import oll.protocol.Common;
import oll.protocol.Config;
import oll.protocol.Plugin;

final class HostTest {
    private static final Common.TraceContext TRACE = Common.TraceContext.newBuilder()
        .setCorrelationId("00000000-0000-4000-8000-000000000001")
        .setParentCallId(41)
        .setCallDepth(2)
        .setCausalDepth(1)
        .build();

    @TempDir Path temporaryDirectory;

    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(
        Thread.ofVirtual().name("host-test-", 0).factory());

    @AfterEach
    void stopExecutor() { executor.shutdownNow(); }

    @Test
    void transfersAnEmptyArtifactWithoutInventingAChunk() throws Exception {
        Path source = Files.createFile(temporaryDirectory.resolve("empty.bin"));
        var fixture = hostFixture(64 * 1024);
        var scope = new JobScope();
        var cancellation = new Cancellation();
        var artifactId = artifactId("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");

        var stored = fixture.host().storeArtifact(
            scope,
            cancellation,
            TRACE,
            "00000000-0000-4000-8000-000000000011",
            artifactId,
            source,
            "empty.bin",
            "application/octet-stream");

        var start = fixture.stream().message(0);
        assertEquals(0, start.getArtifactStart().getChunkCount());
        assertEquals(0, start.getArtifactStart().getArtifact().getSizeBytes());
        fixture.host().route(reply(start)
            .setArtifactAccepted(Plugin.ArtifactTransferAccepted.newBuilder()
                .setArtifactId(artifactId))
            .build());

        var complete = fixture.stream().message(1);
        assertEquals(Plugin.PluginEnvelope.PayloadCase.ARTIFACT_COMPLETE,
            complete.getPayloadCase());
        fixture.host().route(reply(complete)
            .setArtifactStored(Plugin.ArtifactStored.newBuilder().setArtifactId(artifactId))
            .build());

        var descriptor = stored.toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(artifactId, descriptor.getArtifactId());
        assertEquals(2, fixture.stream().messageCount());
        scope.validateResultArtifacts(java.util.List.of(descriptor));
    }

    @Test
    void streamsChunksInOrderAndVerifiesTheFileAgainDuringTransfer() throws Exception {
        byte[] bytes = new byte[70_000];
        for (int index = 0; index < bytes.length; index++) bytes[index] = (byte) index;
        Path source = temporaryDirectory.resolve("payload.bin");
        Files.write(source, bytes);
        var fixture = hostFixture(64 * 1024);
        var artifactId = artifactId("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");

        var stored = fixture.host().storeArtifact(
            new JobScope(),
            new Cancellation(),
            TRACE,
            "00000000-0000-4000-8000-000000000012",
            artifactId,
            source,
            "payload.bin",
            "application/octet-stream");
        var start = fixture.stream().message(0);
        assertEquals(2, start.getArtifactStart().getChunkCount());
        fixture.host().route(reply(start)
            .setArtifactAccepted(Plugin.ArtifactTransferAccepted.newBuilder()
                .setArtifactId(artifactId))
            .build());

        var first = fixture.stream().message(1).getArtifactChunk();
        var second = fixture.stream().message(2).getArtifactChunk();
        assertEquals(0, first.getChunkIndex());
        assertEquals(1, second.getChunkIndex());
        assertArrayEquals(
            bytes,
            first.getData().concat(second.getData()).toByteArray());

        var complete = fixture.stream().message(3);
        fixture.host().route(reply(complete)
            .setArtifactStored(Plugin.ArtifactStored.newBuilder().setArtifactId(artifactId))
            .build());
        assertEquals(bytes.length,
            stored.toCompletableFuture().get(5, TimeUnit.SECONDS).getSizeBytes());
    }

    @Test
    void refusesToCompleteATransferWhenTheSourceChangesAfterPreparation() throws Exception {
        Path source = temporaryDirectory.resolve("mutable.bin");
        Files.writeString(source, "before");
        var fixture = hostFixture(64 * 1024);
        var artifactId = artifactId("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
        var stored = fixture.host().storeArtifact(
            new JobScope(),
            new Cancellation(),
            TRACE,
            "00000000-0000-4000-8000-000000000013",
            artifactId,
            source,
            "mutable.bin",
            "text/plain");
        var start = fixture.stream().message(0);
        Files.writeString(source, "change");

        fixture.host().route(reply(start)
            .setArtifactAccepted(Plugin.ArtifactTransferAccepted.newBuilder()
                .setArtifactId(artifactId))
            .build());

        fixture.stream().message(1);
        var complete = fixture.stream().message(2);
        assertEquals(Plugin.PluginEnvelope.PayloadCase.ARTIFACT_COMPLETE,
            complete.getPayloadCase());
        fixture.host().route(reply(complete)
            .setProtocolError(Common.ProtocolError.newBuilder()
                .setCode(Common.ErrorCode.ERROR_CODE_INVALID_ARGUMENT)
                .setMessage("artifact hash mismatch"))
            .build());

        assertThrows(
            ExecutionException.class,
            () -> stored.toCompletableFuture().get(5, TimeUnit.SECONDS));
    }

    @Test
    void concludesAnAcceptedArtifactTransferWhenCancellationBegins() throws Exception {
        Path source = temporaryDirectory.resolve("cancelled.bin");
        Files.write(source, new byte[70_000]);
        var fixture = hostFixture(64 * 1024);
        var scope = new JobScope();
        var cancellation = new Cancellation();
        var artifactId = artifactId("dddddddd-dddd-4ddd-8ddd-dddddddddddd");
        var stored = fixture.host().storeArtifact(
            scope,
            cancellation,
            TRACE,
            "00000000-0000-4000-8000-000000000014",
            artifactId,
            source,
            "cancelled.bin",
            "application/octet-stream");
        var start = fixture.stream().message(0);
        fixture.stream().setReady(false);
        var artifactsSettled = scope.beginSettlement();
        fixture.host().cancel(
            scope,
            new java.util.concurrent.CancellationException("cancelled"));
        cancellation.cancel(
            Plugin.JobCancellationReason.JOB_CANCELLATION_REASON_USER_REQUEST);
        fixture.host().route(reply(start)
            .setArtifactAccepted(Plugin.ArtifactTransferAccepted.newBuilder()
                .setArtifactId(artifactId))
            .build());
        fixture.stream().setReady(true);

        var complete = fixture.stream().message(1);
        if (complete.getPayloadCase() == Plugin.PluginEnvelope.PayloadCase.ARTIFACT_CHUNK) {
            complete = fixture.stream().message(2);
        }
        assertEquals(Plugin.PluginEnvelope.PayloadCase.ARTIFACT_COMPLETE,
            complete.getPayloadCase());
        fixture.host().route(reply(complete)
            .setProtocolError(Common.ProtocolError.newBuilder()
                .setCode(Common.ErrorCode.ERROR_CODE_CANCELLED)
                .setMessage("artifact transfer cancelled"))
            .build());
        assertThrows(
            ExecutionException.class,
            () -> stored.toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertThrows(
            java.util.concurrent.CompletionException.class,
            () -> artifactsSettled.toCompletableFuture().join());
    }

    @Test
    void waitsForAnArtifactStoredReplyBeforeJobSettlement() throws Exception {
        Path source = temporaryDirectory.resolve("settling.bin");
        Files.writeString(source, "payload");
        var fixture = hostFixture(64 * 1024);
        var scope = new JobScope();
        var artifactId = artifactId("ffffffff-ffff-4fff-8fff-ffffffffffff");
        var stored = fixture.host().storeArtifact(
            scope,
            new Cancellation(),
            TRACE,
            "00000000-0000-4000-8000-000000000017",
            artifactId,
            source,
            "settling.bin",
            "application/octet-stream");
        var start = fixture.stream().message(0);
        fixture.host().route(reply(start)
            .setArtifactAccepted(Plugin.ArtifactTransferAccepted.newBuilder()
                .setArtifactId(artifactId))
            .build());
        fixture.stream().message(1);
        var complete = fixture.stream().message(2);

        var artifactsSettled = scope.beginSettlement();
        fixture.host().cancel(
            scope,
            new java.util.concurrent.CancellationException("settling"));
        assertFalse(artifactsSettled.toCompletableFuture().isDone());
        fixture.host().route(reply(complete)
            .setArtifactStored(Plugin.ArtifactStored.newBuilder().setArtifactId(artifactId))
            .build());

        assertThrows(
            ExecutionException.class,
            () -> stored.toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertThrows(
            java.util.concurrent.CompletionException.class,
            () -> artifactsSettled.toCompletableFuture().join());
    }

    @Test
    void concludesAnAcceptedTransferWhenArtifactWorkCanNoLongerBeScheduled() throws Exception {
        Path source = temporaryDirectory.resolve("executor-stopped.bin");
        Files.writeString(source, "payload");
        var fixture = hostFixture(64 * 1024);
        var artifactId = artifactId("eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee");
        var stored = fixture.host().storeArtifact(
            new JobScope(),
            new Cancellation(),
            TRACE,
            "00000000-0000-4000-8000-000000000016",
            artifactId,
            source,
            "executor-stopped.bin",
            "application/octet-stream");
        var start = fixture.stream().message(0);
        executor.shutdown();

        fixture.host().route(reply(start)
            .setArtifactAccepted(Plugin.ArtifactTransferAccepted.newBuilder()
                .setArtifactId(artifactId))
            .build());

        var complete = fixture.stream().message(1);
        assertEquals(Plugin.PluginEnvelope.PayloadCase.ARTIFACT_COMPLETE,
            complete.getPayloadCase());
        fixture.host().route(reply(complete)
            .setProtocolError(Common.ProtocolError.newBuilder()
                .setCode(Common.ErrorCode.ERROR_CODE_INVALID_ARGUMENT)
                .setMessage("artifact transfer incomplete"))
            .build());
        assertThrows(
            ExecutionException.class,
            () -> stored.toCompletableFuture().get(5, TimeUnit.SECONDS));
    }

    @Test
    void cancellationFailsPendingCallsAndIgnoresTheirLateResponses() {
        var fixture = hostFixture(64 * 1024);
        var scope = new JobScope();
        var response = fixture.host().getConfig(scope, TRACE, null);
        var request = fixture.stream().message(0);

        fixture.host().cancel(scope, new java.util.concurrent.CancellationException("cancelled"));

        assertThrows(
            java.util.concurrent.CompletionException.class,
            () -> response.toCompletableFuture().join());
        fixture.host().route(reply(request)
            .setHostResult(Plugin.HostCallResponse.newBuilder()
                .setGetConfig(Config.GetConfigResponse.getDefaultInstance()))
            .build());
    }

    @Test
    void rejectsAHostResponseThatChangesAnyTraceField() {
        var fixture = hostFixture(64 * 1024);
        var response = fixture.host().getConfig(new JobScope(), TRACE, null);
        var request = fixture.stream().message(0);
        var changedTrace = TRACE.toBuilder().setCausalDepth(2).build();

        assertThrows(
            IllegalStateException.class,
            () -> fixture.host().route(Plugin.PluginEnvelope.newBuilder()
                .setMessageId(100)
                .setReplyTo(request.getMessageId())
                .setTrace(changedTrace)
                .setHostResult(Plugin.HostCallResponse.newBuilder()
                    .setGetConfig(Config.GetConfigResponse.getDefaultInstance()))
                .build()));
        assertThrows(
            java.util.concurrent.CompletionException.class,
            () -> response.toCompletableFuture().join());
    }

    @Test
    void rejectsNestedCallsWhenUnsignedDepthCannotBeIncremented() {
        var stream = new TestClientStream();
        var sender = new Sender(stream, error -> {});
        var host = new Host(sender, 64 * 1024, 0xffff_ffffL, executor);
        var scope = new JobScope();
        var context = new ActionContext(
            "00000000-0000-4000-8000-000000000015",
            null,
            TRACE.toBuilder().setCallDepth(-1).build(),
            host,
            new Cancellation(),
            scope,
            41);

        assertThrows(IllegalStateException.class, context::getConfig);
        assertEquals(0, stream.messageCount());
    }

    @Test
    void rejectsUserOutputAsSoonAsCancellationBegins() {
        var fixture = hostFixture(64 * 1024);
        var scope = new JobScope();
        scope.beginSettlement();

        assertThrows(IllegalStateException.class, () -> fixture.host().log(
            scope,
            TRACE,
            Common.LogLevel.LOG_LEVEL_INFO,
            "test",
            "too late",
            java.util.Map.of()));
        assertEquals(0, fixture.stream().messageCount());
    }

    @Test
    void boundsLateHostReplySuppressionForLongRunningSessions() {
        var fixture = hostFixture(64 * 1024);
        Plugin.PluginEnvelope first = null;
        Plugin.PluginEnvelope newest = null;
        for (int index = 0; index <= Host.MAX_RETIRED_REQUESTS; index++) {
            var scope = new JobScope();
            fixture.host().getConfig(scope, TRACE, null);
            var request = fixture.stream().message(index);
            if (first == null) first = request;
            newest = request;
            fixture.host().cancel(
                scope,
                new java.util.concurrent.CancellationException("cancelled"));
        }

        var newestReply = reply(newest)
            .setHostResult(Plugin.HostCallResponse.newBuilder()
                .setGetConfig(Config.GetConfigResponse.getDefaultInstance()))
            .build();
        assertDoesNotThrow(() -> fixture.host().route(newestReply));

        var firstReply = reply(first)
            .setHostResult(Plugin.HostCallResponse.newBuilder()
                .setGetConfig(Config.GetConfigResponse.getDefaultInstance()))
            .build();
        assertThrows(IllegalStateException.class, () -> fixture.host().route(firstReply));
    }

    private HostFixture hostFixture(long maximumChunkBytes) {
        var stream = new TestClientStream();
        var sender = new Sender(stream, error -> {});
        var host = new Host(sender, maximumChunkBytes, 8, executor);
        return new HostFixture(host, stream);
    }

    private record HostFixture(Host host, TestClientStream stream) {}

    private static Common.PluginArtifactId artifactId(String value) {
        return Common.PluginArtifactId.newBuilder().setValue(value).build();
    }

    private static Plugin.PluginEnvelope.Builder reply(Plugin.PluginEnvelope request) {
        return Plugin.PluginEnvelope.newBuilder()
            .setMessageId(100 + request.getMessageId())
            .setReplyTo(request.getMessageId())
            .setTrace(TRACE);
    }
}
