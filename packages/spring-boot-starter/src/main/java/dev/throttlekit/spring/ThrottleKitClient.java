package dev.throttlekit.spring;

/** Calls POST /v1/check. Provide your own bean of this type to replace the default. */
public interface ThrottleKitClient {

    /**
     * @throws ThrottleKitException when no decision could be made (timeout, network, error status)
     */
    Decision check(CheckRequest request);

    /**
     * Opens a connection and exercises the client's code paths before real traffic arrives, so the first
     * protected request doesn't time out on a cold JVM. Must not throw. Default: nothing.
     */
    default void warmUp() {
    }
}
