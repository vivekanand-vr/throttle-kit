package dev.throttlekit.limiter.auth;

/** What a service key may call (docs/PRODUCT.md §11). ADMIN can do everything CHECK can. */
public enum KeyScope {
    CHECK,
    ADMIN;

    public boolean allows(KeyScope required) {
        return this == ADMIN || this == required;
    }
}
