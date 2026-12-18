package az.inci.zdroid.api.common;

import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;

/**
 * Turning ERP procedure failures into answers for the user. A rule the procedure raised on purpose
 * (error number 50000 or above), or a non-empty @ERROR_MESSAGE it returned, becomes 422
 * {@code erp_rejected} with the ERP's own text. Any other database error is rethrown, logged and
 * answered as a generic 500. Throwing inside a transaction rolls it back.
 */
public final class ErpCalls {

    private ErpCalls() {
    }

    public static void run(Runnable call) {
        get(() -> {
            call.run();
            return null;
        });
    }

    public static <T> T get(Supplier<T> call) {
        try {
            return call.get();
        } catch (DataAccessException e) {
            String message = Sql.businessErrorMessage(e).orElseThrow(() -> e);
            throw rejected(message);
        }
    }

    /** For procedures that report problems through an @ERROR_MESSAGE output parameter. */
    public static void requireNoMessage(String errorMessage) {
        if (errorMessage != null && !errorMessage.isBlank()) {
            throw rejected(errorMessage.trim());
        }
    }

    private static ApiException rejected(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "erp_rejected", message);
    }
}
