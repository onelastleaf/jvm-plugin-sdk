/**
 * Defines the Java API for trusted onelastleaf process plugins.
 *
 * <p>A plugin declares named actions with {@link
 * org.onelastleaf.plugin.sdk.Plugin.Builder}, connects to the loopback endpoint
 * supplied by {@code oll}, and handles each invocation asynchronously. The SDK
 * owns the gRPC session, protocol ordering, cancellation settlement, and parent
 * liveness monitoring. Plugin code owns the action's returned {@link
 * java.util.concurrent.CompletionStage}: completion of that stage closes the
 * action to further output and host calls.
 *
 * <p>Action handlers receive a job-scoped {@link
 * org.onelastleaf.plugin.sdk.ActionContext}. A context must not be retained
 * after its handler stage completes. Host failures are reported asynchronously
 * as {@link org.onelastleaf.plugin.sdk.HostException}; cancellation is exposed
 * through {@link org.onelastleaf.plugin.sdk.Cancellation} and interruption of
 * the handler's invocation thread.
 *
 * <p>Generated protobuf types in {@code oll.protocol} form the structured data
 * model used by this API. They are generated from the same protocol definitions
 * as {@code oll} and are included in the Java SDK artifact.
 *
 * @since 0.1.0
 */
package org.onelastleaf.plugin.sdk;
