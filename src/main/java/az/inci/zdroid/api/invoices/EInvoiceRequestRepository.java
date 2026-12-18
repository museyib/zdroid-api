package az.inci.zdroid.api.invoices;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Legacy {@code copyToVhf}: SP_SIN_TO_VHF copies a bank-paid, untaxed sales invoice into an
 * e-invoice request (REQ_DOC type 78, DOC_NO = the invoice). The procedure runs its own named
 * transaction and swallows every error without setting @ERROR_MESSAGE, so:
 * <ul>
 *   <li>it must not run inside a caller's transaction (its ROLLBACK by name would fail there), so
 *       the call is made with autocommit;</li>
 *   <li>success is read from the database afterwards: the type-78 request now exists;</li>
 *   <li>a session app-lock per invoice, and the existing-request check, keep two taps from creating
 *       two requests (legacy had no such check).</li>
 * </ul>
 */
@Repository
public class EInvoiceRequestRepository {

    /** A request not cancelled (5 = closed by SP_CLOSE_ORDER-style cancel). */
    private static final String OPEN_REQUEST = """
            SELECT TOP 1 @no = TRX_NO FROM REQ_DOC
            WHERE TRX_TYPE_ID = 78 AND DOC_NO = @inv AND REC_STATUS <> 5 ORDER BY TRX_ID DESC;""";

    private final JdbcClient jdbc;

    public EInvoiceRequestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Invoice> findInvoice(String trxNo) {
        return jdbc.sql("""
                        SELECT A.TRX_NO, A.BP_CODE, A.PAY_METHOD_CODE, A.TAXED_FLAG,
                               (SELECT COUNT(*) FROM IVC_TRX L WHERE L.TRX_NO = A.TRX_NO)
                        FROM ACC_DOC A WHERE A.TRX_NO = :trxNo""")
                .param("trxNo", trxNo)
                .query((rs, n) -> new Invoice(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                        rs.getInt(5)))
                .optional();
    }

    /** Must be called outside any transaction. */
    public CopyResult copy(String invoiceNo, String userId, String deviceId) {
        String resource = "zdroid:vhf:" + invoiceNo;
        return jdbc.sql("""
                        SET NOCOUNT ON;
                        DECLARE @inv NVARCHAR(20) = ?, @res NVARCHAR(255) = ?, @user NVARCHAR(50) = ?, @dev NVARCHAR(100) = ?;
                        DECLARE @r INT, @no NVARCHAR(20), @created BIT = 0, @err NVARCHAR(2048), @msg NVARCHAR(2048);
                        EXEC @r = sp_getapplock @Resource = @res, @LockMode = 'Exclusive', @LockOwner = 'Session',
                                                @LockTimeout = 10000;
                        IF @r >= 0
                        BEGIN
                            BEGIN TRY
                                %1$s
                                IF @no IS NULL
                                BEGIN
                                    EXEC DBO.SP_SIN_TO_VHF @inv, @user, @dev, @msg OUTPUT;
                                    %1$s
                                    SET @created = CASE WHEN @no IS NULL THEN 0 ELSE 1 END;
                                END
                            END TRY
                            BEGIN CATCH
                                SET @err = ERROR_MESSAGE();
                            END CATCH;
                            EXEC sp_releaseapplock @Resource = @res, @LockOwner = 'Session';
                        END
                        SELECT @no, @created, @r, @err;""".formatted(OPEN_REQUEST))
                .params(nvarchar(invoiceNo), nvarchar(resource), nvarchar(userId), nvarchar(deviceId))
                .query((rs, n) -> new CopyResult(rs.getString(1), rs.getBoolean(2), rs.getInt(3) >= 0, rs.getString(4)))
                .single();
    }

    public record Invoice(String trxNo, String customerCode, String payMethod, boolean taxed, int lineCount) {
    }

    /**
     * @param requestNo   the e-invoice request, new or existing; null if none was made
     * @param created     this call created it
     * @param lockTaken   false when another copy of the same invoice was still running
     * @param error       a database error caught during the copy
     */
    public record CopyResult(String requestNo, boolean created, boolean lockTaken, String error) {
    }
}
