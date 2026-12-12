package dev.throttlekit.spring;

/**
 * ThrottleKit couldn't make a decision. Same kinds as the Node SDK's {@code ThrottleKitError}.
 */
public class ThrottleKitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum Kind {
        /** No answer within {@code throttlekit.timeout}. */
        TIMEOUT,
        /** Connection refused, reset, DNS failure, ... */
        NETWORK,
        /** ThrottleKit answered with an error status; see {@link #status()} and {@link #code()}. */
        HTTP,
        /** A 200 whose body isn't a decision. */
        INVALID_RESPONSE
    }

    private final Kind kind;
    private final int status;
    private final String code;
    private final String requestId;

    public ThrottleKitException(Kind kind, String message, int status, String code, String requestId, Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.status = status;
        this.code = code;
        this.requestId = requestId;
    }

    public Kind kind() {
        return kind;
    }

    /** HTTP status for {@link Kind#HTTP}, otherwise 0. */
    public int status() {
        return status;
    }

    /** ThrottleKit's error code, e.g. {@code rule_not_found}; may be null. */
    public String code() {
        return code;
    }

    public String requestId() {
        return requestId;
    }
}
