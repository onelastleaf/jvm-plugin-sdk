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

/** Entry point for constructing and running one onelastleaf process plugin. */
public final class Plugin {
    static final int GRPC_MAXIMUM_MESSAGE_BYTES = Integer.MAX_VALUE;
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

    /**
     * Creates a plugin builder for an immutable PluginId and build version.
     *
     * @param id the lower-case dotted PluginId
     * @param version the nonempty informational build version
     * @return a mutable declaration builder
     */
    public static Builder builder(String id, String version) { return new Builder(id, version); }

    /**
     * Connects to the oll endpoint and returns a stage that completes when the
     * plugin process should exit.
     *
     * @return a read-only stage for the plugin session lifetime
     */
    public CompletionStage<Void> run() {
        String endpoint = System.getenv("OLL_PLUGIN_ENDPOINT");
        if (endpoint == null) throw new IllegalStateException("OLL_PLUGIN_ENDPOINT is required");
        return runAt(endpoint, System.in);
    }

    CompletionStage<Void> runAt(String endpoint, InputStream parentLiveness) {
        String target = endpointTarget(endpoint);
        var channel = ManagedChannelBuilder.forTarget(target)
            .usePlaintext()
            .maxInboundMessageSize(GRPC_MAXIMUM_MESSAGE_BYTES)
            .build();
        var session = new Session(id, version, actions);
        try {
            return session.run(channel, parentLiveness)
                .whenComplete((ignored, error) -> channel.shutdownNow());
        } catch (RuntimeException | Error error) {
            session.onError(error);
            channel.shutdownNow();
            throw error;
        }
    }

    private static String endpointTarget(String value) {
        try {
            URI endpoint = URI.create(value);
            InetAddress address = InetAddress.getByName(endpoint.getHost());
            if (!"http".equals(endpoint.getScheme()) || !address.isLoopbackAddress()
                || endpoint.getPort() <= 0 || endpoint.getPort() > 65535
                || endpoint.getUserInfo() != null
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
        if (value == null) {
            throw new IllegalArgumentException(
                "plugin ID must be a lower-case ASCII dotted DNS name");
        }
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

    /** Mutable declaration builder; call {@link #build()} before starting the plugin. */
    public static final class Builder {
        private final String id;
        private final String version;
        private final Map<String, RegisteredAction> actions = new LinkedHashMap<>();

        private Builder(String id, String version) {
            validateId(id);
            if (version == null || version.isEmpty()) {
                throw new IllegalArgumentException("plugin version must not be empty");
            }
            this.id = id;
            this.version = version;
        }

        /**
         * Registers one action. The handler may finish on any thread and must
         * return a non-null stage and {@link ActionResult}. That stage defines
         * the action lifetime, so it should compose every asynchronous host or
         * artifact operation started by the handler.
         *
         * @param name the unique nonempty action name
         * @param description the non-null human-readable description
         * @param handler the asynchronous action handler
         * @return this builder
         */
        public Builder action(
            String name,
            String description,
            BiFunction<ActionContext, List<String>, ? extends CompletionStage<ActionResult>> handler
        ) {
            if (name == null || name.isEmpty() || description == null || handler == null) {
                throw new IllegalArgumentException(
                    "action name, description, and handler are required");
            }
            if (actions.putIfAbsent(name, new RegisteredAction(description, handler)) != null) {
                throw new IllegalArgumentException("action names must be unique");
            }
            return this;
        }

        /**
         * Creates an immutable plugin declaration.
         *
         * @return the plugin declaration
         */
        public Plugin build() { return new Plugin(id, version, actions); }
    }
}
