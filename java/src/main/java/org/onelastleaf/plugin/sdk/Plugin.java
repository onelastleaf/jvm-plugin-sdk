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

/**
 * Immutable declaration and runtime entry point for one onelastleaf process
 * plugin.
 *
 * <p>Use {@link #builder(String, String)} to register every action before the
 * plugin starts. Calling {@link #run()} connects as a gRPC client to the
 * loopback endpoint supplied by {@code oll}; the plugin does not open a server
 * or choose its own endpoint.
 *
 * <p>The returned session stage represents the lifetime of the plugin process.
 * It completes normally after an orderly host shutdown or when the parent
 * liveness pipe reaches EOF, and exceptionally after a transport or protocol
 * failure. A plugin entry point normally waits for that stage before exiting.
 *
 * <p>Instances are immutable and safe to share after construction. A running
 * process should start one session by calling {@code run()} once.
 *
 * @since 0.1.0
 */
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
     * Creates a declaration builder for an immutable PluginId and build
     * version.
     *
     * <p>The ID must contain at least two lower-case DNS-style labels. Each
     * label may contain ASCII lower-case letters, digits, and internal hyphens;
     * the complete UTF-8 representation must not exceed 191 bytes. The version
     * is informational and is reported during the protocol handshake.
     *
     * @param id the lower-case dotted PluginId
     * @param version the nonempty informational build version
     * @return a mutable declaration builder
     * @throws IllegalArgumentException if the ID or version is invalid
     */
    public static Builder builder(String id, String version) { return new Builder(id, version); }

    /**
     * Connects to {@code OLL_PLUGIN_ENDPOINT} and starts serving actions.
     *
     * <p>The environment value must be an {@code http} URL for an explicit
     * loopback TCP port. The SDK also watches standard input as the
     * parent-liveness pipe. EOF stops active work and completes the returned
     * stage normally; callers should then allow the process to exit.
     *
     * @return the plugin session lifetime
     * @throws IllegalStateException if {@code OLL_PLUGIN_ENDPOINT} is absent
     * @throws IllegalArgumentException if the endpoint is not a valid explicit
     *     loopback URL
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

    /**
     * Mutable builder for a plugin declaration.
     *
     * <p>Action names are unique within one declaration. The builder is not
     * thread-safe; finish registration before sharing the immutable value
     * returned by {@link #build()}.
     *
     * @since 0.1.0
     */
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
         * Registers one asynchronous action.
         *
         * <p>The SDK invokes the handler on a virtual thread with an immutable
         * argument list. The handler may complete on any thread, but it must
         * return a non-null stage and non-null {@link ActionResult}. The stage
         * defines the action lifetime and therefore must compose every host
         * call, artifact transfer, or other asynchronous operation whose result
         * belongs to the job.
         *
         * <p>Cancellation completes {@link Cancellation#future()} and may
         * interrupt the invocation thread. Completion of the handler stage
         * begins settlement: the context stops accepting new work, admitted
         * artifact operations finish, and then the SDK sends exactly one
         * terminal response.
         *
         * @param name the unique nonempty action name
         * @param description the non-null human-readable description
         * @param handler the asynchronous action handler
         * @return this builder
         * @throws IllegalArgumentException if a required value is absent, the
         *     action name is empty, or the name is already registered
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
         * Creates an immutable plugin declaration from the actions registered
         * so far.
         *
         * @return the plugin declaration
         */
        public Plugin build() { return new Plugin(id, version, actions); }
    }
}
