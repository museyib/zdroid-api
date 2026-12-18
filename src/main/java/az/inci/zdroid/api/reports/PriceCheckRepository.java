package az.inci.zdroid.api.reports;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import java.math.BigDecimal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Legacy {@code checkPrice}: SP_CHECK_PRICE compares a shelf price with the price list and logs the
 * check in PRICE_CHECK. The procedure only serves store users (RET...), finds the item by barcode, and
 * records at most one check per user, item and price code a day. Its @status is a BIT, so the
 * procedure's "2" (not a store user, unknown barcode, no price) arrives as 1, like a mismatch.
 */
@Repository
public class PriceCheckRepository {

    private final JdbcClient jdbc;

    public PriceCheckRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PriceCheckResult check(String barcode, String priceCode, BigDecimal shelfPrice, String userId,
                                  String deviceId) {
        return jdbc.sql("""
                        SET NOCOUNT ON;
                        DECLARE @status BIT, @message NVARCHAR(MAX);
                        EXEC DBO.SP_CHECK_PRICE @barcode = ?, @price_code = ?, @price = ?, @user_id = ?,
                                                @mac_address = ?, @status = @status OUTPUT, @message = @message OUTPUT;
                        SELECT @status, @message;""")
                .params(nvarchar(barcode), nvarchar(priceCode), shelfPrice, nvarchar(userId), nvarchar(deviceId))
                .query((rs, n) -> {
                    boolean failed = rs.getBoolean(1) || rs.wasNull();
                    return new PriceCheckResult(!failed, rs.getString(2));
                })
                .single();
    }

    /**
     * @param matches the shelf price equals the system price (the check is logged as fixed)
     * @param message the ERP's explanation when it does not, in Azerbaijani
     */
    public record PriceCheckResult(boolean matches, String message) {
    }
}
