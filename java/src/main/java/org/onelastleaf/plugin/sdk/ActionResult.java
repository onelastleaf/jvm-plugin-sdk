package org.onelastleaf.plugin.sdk;

import java.util.List;
import oll.protocol.Config;
import oll.protocol.Plugin;

public record ActionResult(Config.ConfigValue result, List<Plugin.ArtifactDescriptor> artifacts) {
    public ActionResult {
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
    }

    public static ActionResult string(String value) {
        return new ActionResult(
            Config.ConfigValue.newBuilder().setStringValue(value).build(),
            List.of());
    }
}
