package dev.throttlekit.limiter.algorithm;

/** Supported algorithms. {@link #keySuffix()} is appended to the Redis key (docs/PRODUCT.md §10.3). */
public enum Algorithm {
    FIXED_WINDOW("fw", "lua/fixed_window.lua"),
    SLIDING_WINDOW("sw", "lua/sliding_window.lua"),
    TOKEN_BUCKET("tb", "lua/token_bucket.lua"),
    LEAKY_BUCKET("lb", "lua/leaky_bucket.lua");

    private final String keySuffix;
    private final String scriptPath;

    Algorithm(String keySuffix, String scriptPath) {
        this.keySuffix = keySuffix;
        this.scriptPath = scriptPath;
    }

    public String keySuffix() {
        return keySuffix;
    }

    public String scriptPath() {
        return scriptPath;
    }
}
