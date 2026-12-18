package az.inci.zdroid.api.common;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.IdempotencyStore.StoredResponse;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * The common shape of every upload that writes into the ERP:
 * <ol>
 *   <li>one transaction around everything;</li>
 *   <li>the per-user staging lock;</li>
 *   <li>replay of an earlier identical request (same user, Idempotency-Key and body);</li>
 *   <li>the work itself (validation, staging, ERP procedure);</li>
 *   <li>business errors raised by ERP procedures become 422 {@code erp_rejected} with the ERP's message;</li>
 *   <li>the result is stored so a retry gets the same answer.</li>
 * </ol>
 * Any exception rolls the whole transaction back, so a failed request leaves nothing behind.
 */
@Component
public class IdempotentWriter {

    private static final Logger log = LoggerFactory.getLogger(IdempotentWriter.class);

    private final IdempotencyStore store;
    private final UserStagingLock lock;
    private final JsonMapper json;

    public IdempotentWriter(IdempotencyStore store, UserStagingLock lock, JsonMapper json) {
        this.store = store;
        this.lock = lock;
        this.json = json;
    }

    @Transactional
    public <R> Outcome<R> execute(CurrentUser user, String idempotencyKey, String operation, Object request,
                                  Class<R> resultType, Supplier<R> work) {
        String key = IdempotencyStore.requireValidKey(idempotencyKey);
        String hash = IdempotencyStore.sha256(json.writeValueAsBytes(request));

        lock.lock(user.userId());

        Optional<StoredResponse> earlier = store.replay(user.userId(), key, operation, hash);
        if (earlier.isPresent()) {
            log.info("Replaying {} for user {} (key {})", operation, user.userId(), key);
            return new Outcome<>(json.readValue(earlier.get().body(), resultType), true);
        }

        R result;
        try {
            result = work.get();
        } catch (DataAccessException e) {
            // A rule raised by an ERP procedure is meant for the user; any other database error is not.
            String message = Sql.businessErrorMessage(e).orElseThrow(() -> e);
            log.info("ERP rejected {} of user {}: {}", operation, user.userId(), message);
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "erp_rejected", message);
        }

        store.save(user.userId(), key, operation, hash, HttpStatus.CREATED.value(), json.writeValueAsString(result));
        return new Outcome<>(result, false);
    }

    /** @param replayed true when this is the stored answer to an earlier, identical request */
    public record Outcome<R>(R result, boolean replayed) {
    }
}
