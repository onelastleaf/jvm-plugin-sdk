package org.onelastleaf.plugin.sdk;

import java.util.List;
import oll.protocol.Config;
import oll.protocol.Plugin;

/**
 * Immutable terminal value returned by an action handler.
 *
 * @param result optional structured result; {@code null} means no result value
 * @param artifacts descriptors previously acknowledged by
 *     {@link ActionContext#storeArtifact}
 */
public record ActionResult(Config.ConfigValue result, List<Plugin.ArtifactDescriptor> artifacts) {
    /**
     * Creates an immutable terminal result.
     *
     * @param result the optional structured result
     * @param artifacts descriptors previously acknowledged by oll, or {@code null} for none
     */
    public ActionResult {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
    }

    /**
     * Creates a result containing one string and no artifacts.
     *
     * @param value the string result
     * @return an immutable action result
     */
    public static ActionResult string(String value) {
        return new ActionResult(
            Config.ConfigValue.newBuilder().setStringValue(value).build(),
            List.of());
    }
}
