package org.onelastleaf.plugin.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import oll.protocol.Plugin.JobCancellationReason;

final class PluginTest {
    @Test void validatesIdentityAndResults() {
        assertThrows(IllegalArgumentException.class, () -> Plugin.builder("invalid", "0.1.0"));
        assertThrows(IllegalArgumentException.class, () -> Plugin.builder(null, "0.1.0"));
        assertThrows(IllegalArgumentException.class, () -> Plugin.builder("org.example.test", null));
        assertThrows(IllegalArgumentException.class, () -> Plugin.builder("org.example.test", "0.1.0")
            .action("test", null, (context, arguments) ->
                CompletableFuture.completedFuture(ActionResult.string("value"))));
        assertEquals("value", ActionResult.string("value").result().getStringValue());
        assertTrue(Plugin.UUID_V4.matcher(
            "0f337c0c-51d6-44a9-a691-a31fce775ab1").matches());
        assertFalse(Plugin.UUID_V4.matcher(
            "0f337c0c-51d6-14a9-a691-a31fce775ab1").matches());
    }

    @Test void exposesAReadOnlyCancellationSignalAndItsReason() {
        var cancellation = new Cancellation();
        CompletionStage<Void> signal = cancellation.future();
        signal.toCompletableFuture().complete(null);
        assertFalse(cancellation.isCancelled());

        cancellation.cancel(JobCancellationReason.JOB_CANCELLATION_REASON_DEADLINE);

        assertTrue(cancellation.isCancelled());
        assertEquals(
            JobCancellationReason.JOB_CANCELLATION_REASON_DEADLINE,
            cancellation.reason());
        cancellation.future().toCompletableFuture().join();
    }
}
