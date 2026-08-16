package org.onelastleaf.plugin.sdk;

import io.grpc.ManagedChannelBuilder;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

public final class Plugin {
    public static final String PROTOCOL_SCHEMA_SHA256 =
        "21c145638fbe6a1f2d9a2cb2114403d4bee4da3c0adbac09e805a98a77d0d4da";
    static final int MAXIMUM_ENVELOPE_BYTES = 64 * 1024 * 1024;
    static final Pattern UUID_V4 = Pattern.compile(
        "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

    record RegisteredAction(
        String description,
        BiFunction<ActionContext, List<String>, ? extends CompletionStage<ActionResult>> handler
    ) {}

    private final String id;
    private final String version;
    private final Map<String, RegisteredAction> actions;

    private Plugin(String id, String version, Map<String, RegisteredAction> actions) {
        this.id = id;
        this.version = version;
        this.actions = Map.copyOf(actions);
    }

    public static Builder builder(String id, String version) { return new Builder(id, version); }

    public CompletionStage<Void> run() {
        String endpoint = System.getenv("OLL_PLUGIN_ENDPOINT");
        if (endpoint == null) throw new IllegalStateException("OLL_PLUGIN_ENDPOINT is required");
        return runAt(endpoint, System.in);
    }

    CompletionStage<Void> runAt(String endpoint, InputStream parentLiveness) {
        String target = endpointTarget(endpoint);
        var channel = ManagedChannelBuilder.forTarget(target)
            .usePlaintext()
            .maxInboundMessageSize(MAXIMUM_ENVELOPE_BYTES)
            .build();
        var session = new Session(id, version, actions, channel, parentLiveness);
        return session.run().whenComplete((ignored, error) -> channel.shutdownNow());
    }

    private static String endpointTarget(String value) {
        try {
            URI endpoint = URI.create(value);
            InetAddress address = InetAddress.getByName(endpoint.getHost());
            if (!"http".equals(endpoint.getScheme()) || !address.isLoopbackAddress()
                || endpoint.getPort() <= 0 || endpoint.getUserInfo() != null
                || !(endpoint.getPath().isEmpty() || endpoint.getPath().equals("/"))
                || endpoint.getQuery() != null || endpoint.getFragment() != null) {
                throw new IllegalArgumentException();
            }
            return endpoint.getHost().contains(":")
                ? "[" + endpoint.getHost() + "]:" + endpoint.getPort()
                : endpoint.getHost() + ":" + endpoint.getPort();
        } catch (Exception error) {
            throw new IllegalArgumentException(
                "OLL_PLUGIN_ENDPOINT must be an http loopback URL with an explicit port",
                error);
        }
    }

    private static void validateId(String value) {
        String[] labels = value.split("\\.", -1);
        if (value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 191 || labels.length < 2) {
            throw new IllegalArgumentException("plugin ID must be a lower-case ASCII dotted DNS name");
        }
        for (String label : labels) {
            if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) {
                throw new IllegalArgumentException("plugin ID must be a lower-case ASCII dotted DNS name");
            }
        }
    }

    public static final class Builder {
        private final String id;
        private final String version;
        private final Map<String, RegisteredAction> actions = new LinkedHashMap<>();

        private Builder(String id, String version) {
            validateId(id);
            if (version.isEmpty()) throw new IllegalArgumentException("plugin version must not be empty");
            this.id = id;
            this.version = version;
        }

        public Builder action(
            String name,
            String description,
            BiFunction<ActionContext, List<String>, ? extends CompletionStage<ActionResult>> handler
        ) {
            if (name.isEmpty() || handler == null || actions.putIfAbsent(name, new RegisteredAction(description, handler)) != null) {
                throw new IllegalArgumentException("action names must be nonempty and unique");
            }
            return this;
        }

        public Plugin build() { return new Plugin(id, version, actions); }
    }
}
