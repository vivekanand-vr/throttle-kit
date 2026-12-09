package dev.throttlekit.limiter.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Postgres access for {@code api_credential} (Flyway V1). */
@Repository
public class ServiceKeyRepository {

    private static final String COLUMNS = "id, name, key_prefix, scope, created_at, last_used_at, revoked_at";

    private final JdbcClient jdbc;

    public ServiceKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public ServiceKey insert(String name, String keyPrefix, String keyHash, KeyScope scope) {
        return jdbc.sql("""
                INSERT INTO api_credential (id, name, key_prefix, key_hash, scope)
                VALUES (:id, :name, :prefix, :hash, :scope)
                RETURNING """ + " " + COLUMNS)
                .param("id", UUID.randomUUID())
                .param("name", name)
                .param("prefix", keyPrefix)
                .param("hash", keyHash)
                .param("scope", scope.name())
                .query(ServiceKeyRepository::map).single();
    }

    /** Active (not revoked) key with this hash. */
    public Optional<ServiceKey> findActiveByHash(String keyHash) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM api_credential WHERE key_hash = :hash AND revoked_at IS NULL")
                .param("hash", keyHash)
                .query(ServiceKeyRepository::map).optional();
    }

    public List<ServiceKey> findAll() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM api_credential ORDER BY created_at")
                .query(ServiceKeyRepository::map).list();
    }

    public long count() {
        return jdbc.sql("SELECT count(*) FROM api_credential").query(Long.class).single();
    }

    /** @return the revoked key's hash, so caches can drop it; empty if no active key had this id */
    public Optional<String> revoke(UUID id) {
        return jdbc.sql("""
                UPDATE api_credential SET revoked_at = now()
                 WHERE id = :id AND revoked_at IS NULL
                RETURNING key_hash""")
                .param("id", id)
                .query(String.class).optional();
    }

    public boolean exists(UUID id) {
        return jdbc.sql("SELECT count(*) FROM api_credential WHERE id = :id").param("id", id)
                .query(Long.class).single() > 0;
    }

    public void touch(UUID id) {
        jdbc.sql("UPDATE api_credential SET last_used_at = now() WHERE id = :id").param("id", id).update();
    }

    private static ServiceKey map(ResultSet rs, int rowNum) throws SQLException {
        return new ServiceKey(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("key_prefix"),
                KeyScope.valueOf(rs.getString("scope")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                instant(rs.getObject("last_used_at", OffsetDateTime.class)),
                instant(rs.getObject("revoked_at", OffsetDateTime.class)));
    }

    private static java.time.Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
