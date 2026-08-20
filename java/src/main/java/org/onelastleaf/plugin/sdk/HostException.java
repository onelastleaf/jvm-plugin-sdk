package org.onelastleaf.plugin.sdk;

import java.io.Serial;
import oll.protocol.Common;

/** Indicates that oll rejected a host capability request. */
public final class HostException extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    private final Common.ProtocolError error;

    HostException(Common.ProtocolError error) {
        super("host rejected request (" + error.getCode() + "): " + error.getMessage());
        this.error = error;
    }

    /**
     * Returns the structured protocol error supplied by oll.
     *
     * @return the immutable protocol error
     */
    public Common.ProtocolError protocolError() { return error; }
}
