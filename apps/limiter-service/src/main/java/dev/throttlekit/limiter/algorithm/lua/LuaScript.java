package dev.throttlekit.limiter.algorithm.lua;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.springframework.core.io.ClassPathResource;

/**
 * A Lua script and its SHA-1 digest.
 *
 * <p>Redis identifies a cached script by the SHA-1 of its source, so the digest is computed
 * locally. {@code EVALSHA} can be tried without asking Redis first, and the app can start while
 * Redis is down.
 */
public record LuaScript(String name, String source, String sha1) {

    public static LuaScript fromClasspath(String path) {
        ClassPathResource resource = new ClassPathResource(path);
        try (InputStream in = resource.getInputStream()) {
            String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return new LuaScript(resource.getFilename(), source, sha1Hex(source));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read Lua script " + path, e);
        }
    }

    public byte[] sourceBytes() {
        return source.getBytes(StandardCharsets.UTF_8);
    }

    static String sha1Hex(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(source.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 not available", e);
        }
    }

    @Override
    public String toString() {
        return name + "@" + sha1.substring(0, 8);
    }
}
