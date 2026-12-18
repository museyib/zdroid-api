package az.inci.zdroid.api.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Remembers the outcome of write requests per (user, Idempotency-Key) in ZDROID.IDEMPOTENCY_KEY.
 * Offline devices retry uploads after timeouts; without this a retry would create a second ERP
 * document. Only successful outcomes are stored, inside the same transaction as the write, so a
 * failed request leaves nothing behind and can simply be retried.
 *
 * <p>Callers must serialise requests per user (see the per-user application lock) so two
 * concurrent retries of the same key cannot both miss the stored row.
 */
@Repository
public class IdempotencyStore {

    public static final String HEADER = "Idempotency-Key";
    /** Response header: "true" when the answer is the stored result of an earlier identical request. */
    public static final String REPLAYED_HEADER = "Idempotent-Replayed";
    private static final Pattern VALID_KEY = Pattern.compile("[A-Za-z0-9_-]{8,100}");

    private final JdbcClient jdbc;

    public IdempotencyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public static String requireValidKey(String key) {
        if (key == null || !VALID_KEY.matcher(key).matches()) {
            throw ApiException.badRequest("invalid_idempotency_key",
                    HEADER + " must be 8-100 characters of letters, digits, '-' or '_' (a UUID is ideal).");
        }
        return key;
    }

    public static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Optional<StoredResponse> find(String userId, String key) {
        return jdbc.sql("""
                        SELECT OPERATION, REQUEST_HASH, RESPONSE_STATUS, RESPONSE_BODY
                        FROM ZDROID.IDEMPOTENCY_KEY
                        WHERE USER_ID = :userId AND IDEMPOTENCY_KEY = :key""")
                .param("userId", userId)
                .param("key", key)
                .query((rs, n) -> new StoredResponse(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4)))
                .optional();
    }

    public void save(String userId, String key, String operation, String requestHash, int status, String body) {
        jdbc.sql("""
                        INSERT INTO ZDROID.IDEMPOTENCY_KEY
                            (USER_ID, IDEMPOTENCY_KEY, OPERATION, REQUEST_HASH, RESPONSE_STATUS, RESPONSE_BODY)
                        VALUES (:userId, :key, :operation, :hash, :status, :body)""")
                .param("userId", userId)
                .param("key", key)
                .param("operation", operation)
                .param("hash", requestHash)
                .param("status", status)
                .param("body", body)
                .update();
    }

    /**
     * The earlier response if this key was already used for the same operation and body;
     * 422 if the key was used for something else (a client bug that must not be papered over).
     */
    public Optional<StoredResponse> replay(String userId, String key, String operation, String requestHash) {
        Optional<StoredResponse> stored = find(userId, key);
        stored.ifPresent(s -> {
            if (!s.operation().equals(operation) || !s.requestHash().equals(requestHash)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency_key_reused",
                        "This " + HEADER + " was already used for a different request.");
            }
        });
        return stored;
    }

    public static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    public record StoredResponse(String operation, String requestHash, int status, String body) {
    }
}
