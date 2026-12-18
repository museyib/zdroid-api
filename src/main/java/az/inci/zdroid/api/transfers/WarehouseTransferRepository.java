package az.inci.zdroid.api.transfers;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.AmountLimit;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.WarehouseTransferRequest;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Legacy {@code sendWhsTransfer} + {@code commitWhsTransfer}: stage the lines in
 * ANDROID_WHS_TRANSFER, then let the ERP build the transfer request document from them. Write
 * methods must run inside the caller's transaction, holding the {@code UserStagingLock}.
 */
@Repository
public class WarehouseTransferRepository {

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public WarehouseTransferRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Like legacy, first removes this user's rows the ERP has not processed yet (STATUS = 0), so
     * leftovers of an earlier failed upload are not turned into a document now.
     */
    public void stage(String userId, String deviceId, WarehouseTransferRequest t) {
        jdbc.sql("DELETE FROM ANDROID_WHS_TRANSFER WHERE STATUS = 0 AND USER_ID = :userId")
                .param("userId", userId)
                .update();
        jdbcTemplate.batchUpdate("""
                        INSERT INTO ANDROID_WHS_TRANSFER (WHS_CODE_FROM, WHS_CODE_TO, INV_CODE, QUANTITY, USER_ID, TERMINAL)
                        VALUES (?, ?, ?, ?, ?, ?)""",
                t.lines(), 500, (ps, line) -> {
                    ps.setString(1, t.fromWarehouse());
                    ps.setString(2, t.toWarehouse());
                    ps.setString(3, line.itemCode());
                    ps.setBigDecimal(4, line.quantity());
                    ps.setString(5, userId);
                    ps.setString(6, deviceId);
                });
    }

    public void createDocument(String userId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_CREATE_RINV_DOC_FROM_ANDROID_WHS_TRANSFER ?", nvarchar(userId));
    }

    public Optional<AmountLimit> findAmountLimit(String warehouseCode) {
        return jdbc.sql("""
                        SELECT WHS_CODE, MAX_AMOUNT_LIMIT, MAX_AMOUNT_LIMIT - DBO.FN_GET_WHS_AMOUNT(WHS_CODE)
                        FROM WHS_MASTER WHERE WHS_CODE = :whs""")
                .param("whs", warehouseCode)
                .query((rs, n) -> new AmountLimit(rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3)))
                .optional();
    }
}
