package org.onelastleaf.plugin.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;

final class PluginTest {
    @Test void validatesIdentityAndPublishesFingerprint() {
        assertThrows(IllegalArgumentException.class, () -> Plugin.builder("invalid", "0.1.0"));
        assertEquals(
            "21c145638fbe6a1f2d9a2cb2114403d4bee4da3c0adbac09e805a98a77d0d4da",
            Plugin.PROTOCOL_SCHEMA_SHA256);
        assertEquals("value", ActionResult.string("value").result().getStringValue());
        assertEquals(true, Plugin.UUID_V4.matcher(
            "0f337c0c-51d6-44a9-a691-a31fce775ab1").matches());
        assertEquals(false, Plugin.UUID_V4.matcher(
            "0f337c0c-51d6-14a9-a691-a31fce775ab1").matches());
    }
}
