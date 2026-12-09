package dev.throttlekit.limiter.support;

/** Service keys shared by every test context that uses {@link SharedContainers}' Postgres. */
public final class TestKeys {

    /** Bootstrapped as ADMIN by whichever context starts first; all contexts use the same secret. */
    public static final String ADMIN = "tk_test_bootstrap_admin_key_0001";

    private TestKeys() {}
}
