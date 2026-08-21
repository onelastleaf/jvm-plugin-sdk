package org.onelastleaf.plugin.sdk;

import java.util.List;
import oll.protocol.Config;
import oll.protocol.Plugin;

/**
 * Immutable terminal value returned by an action handler's completion stage.
 *
 * <p>The result value is optional. Every artifact listed here must equal a
 * descriptor previously returned by {@link ActionContext#storeArtifact}; the
 * SDK rejects duplicate, unknown, or modified descriptors during job
 * settlement. The artifact list is defensively copied and preserves caller
 * order.
 *
 * @param result optional structured result; {@code null} means no result value
 * @param artifacts descriptors previously acknowledged by
 *     {@link ActionContext#storeArtifact}
 * @since 0.1.0
 */
public record ActionResult(Config.ConfigValue result, List<Plugin.ArtifactDescriptor> artifacts) {
    /**
     * Creates an immutable terminal result.
     *
     * @param result the optional structured result
     * @param artifacts descriptors previously acknowledged by oll, or {@code null} for none
     * @throws NullPointerException if the artifact list contains {@code null}
     */
    public ActionResult {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
    }

    /**
     * Creates a result containing one string and no artifacts.
     *
     * @param value the string result
     * @return an immutable action result
     * @throws NullPointerException if {@code value} is {@code null}
     */
    public static ActionResult string(String value) {
        return new ActionResult(
            Config.ConfigValue.newBuilder().setStringValue(value).build(),
            List.of());
    }
}
