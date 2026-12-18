package az.inci.zdroid.api.customers;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Writes to a customer's account with a sales unit (SBE_BP) and to its delivery point. The ERP
 * procedures take FLOAT amounts, as legacy sent them.
 */
@Repository
public class CustomerAccountRepository {

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public CustomerAccountRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** The customer is linked to the sales unit (has a row in SBE_BP). */
    public boolean accountExists(String customer, String salesUnit) {
        return jdbc.sql("SELECT COUNT(*) FROM SBE_BP WHERE BP_CODE = :bp AND SBE_CODE = :sbe")
                .param("bp", customer)
                .param("sbe", salesUnit)
                .query(Integer.class)
                .single() > 0;
    }

    /**
     * Legacy {@code addLocation}: replaces the delivery point, then SP_RESTORE_CREDIT_LIMIT puts back
     * credit limits kept in SBE_BP_BAK (limits held back until the location was recorded).
     */
    public void saveLocation(String customer, BigDecimal latitude, BigDecimal longitude, String userId) {
        jdbc.sql("DELETE FROM DELIVER_POINT_COORDINATE WHERE TARGET_CODE = :bp")
                .param("bp", customer)
                .update();
        jdbc.sql("""
                        INSERT INTO DELIVER_POINT_COORDINATE (LATITUDE, LONGITUDE, TARGET_CODE, CREATED_BY)
                        VALUES (:lat, :lon, :bp, :user)""")
                .param("lat", latitude.toPlainString())
                .param("lon", longitude.toPlainString())
                .param("bp", customer)
                .param("user", userId)
                .update();
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_RESTORE_CREDIT_LIMIT ?", nvarchar(customer));
    }

    public void updateCreditLimit(String customer, String salesUnit, BigDecimal amount, String userId,
                                  String deviceId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_UPDATE_CREDIT_LIMIT ?, ?, ?, ?, ?", nvarchar(customer),
                nvarchar(salesUnit), amount.doubleValue(), nvarchar(userId), nvarchar(deviceId));
    }

    public void updateSaleTarget(String customer, String salesUnit, BigDecimal amount) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_UPDATE_SALE_TARGET ?, ?, ?", nvarchar(customer),
                nvarchar(salesUnit), amount.doubleValue());
    }

    public void updatePaymentTarget(String customer, String salesUnit, BigDecimal amount) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_UPDATE_PAYMENT_TARGET ?, ?, ?", nvarchar(customer),
                nvarchar(salesUnit), amount.doubleValue());
    }
}
