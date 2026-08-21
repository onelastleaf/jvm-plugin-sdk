package org.onelastleaf.plugin.sdk;

import java.io.Serial;
import oll.protocol.Common;

/**
 * Indicates that {@code oll} rejected a host capability request.
 *
 * <p>An asynchronous method on {@link ActionContext} completes exceptionally
 * with this type when the host returns either a capability-specific error or a
 * protocol error. The exception message is a concise diagnostic; use {@link
 * #protocolError()} for the structured, machine-readable details.
 *
 * @since 0.1.0
 */
public final class HostException extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    /**
     * Structured error returned by the host.
     *
     * @serial
     */
    private final Common.ProtocolError error;

    HostException(Common.ProtocolError error) {
        super("host rejected request (" + error.getCode() + "): " + error.getMessage());
        this.error = error;
    }

    /**
     * Returns the structured protocol error supplied by oll.
     *
     * <p>The returned protobuf message is immutable and contains the host error
     * code and human-readable message.
     *
     * @return the immutable protocol error
     */
    public Common.ProtocolError protocolError() { return error; }
}
