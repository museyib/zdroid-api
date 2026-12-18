package az.inci.zdroid.api.labels;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Legacy {@code sendBarcodePrintInfo}: a user's list of shelf labels to print, kept in
 * INV_BC_LABELS and INV_BARCODE_USER and printed from the ERP. Each upload replaces the list.
 */
@Repository
public class LabelPrintRepository {

    private final JdbcClient jdbc;

    public LabelPrintRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void clear(String userId) {
        jdbc.sql("DELETE FROM INV_BARCODE_USER WHERE USER_ID = :user").param("user", userId).update();
        jdbc.sql("DELETE FROM INV_BC_LABELS WHERE USER_ID = :user").param("user", userId).update();
    }

    /**
     * SP_INSERT_BARCODE_PRINT_DATA adds one barcode. Its @status is 1 when the barcode is unknown
     * (nothing is added then). Returns true when the barcode was added.
     */
    public boolean add(String userId, String barcode, int quantity) {
        Boolean failed = jdbc.sql("""
                        SET NOCOUNT ON;
                        DECLARE @status BIT, @message NVARCHAR(MAX);
                        EXEC DBO.SP_INSERT_BARCODE_PRINT_DATA ?, ?, ?, @status OUTPUT, @message OUTPUT;
                        SELECT @status;""")
                .params(nvarchar(barcode), quantity, nvarchar(userId))
                .query(Boolean.class)
                .single();
        return !Boolean.TRUE.equals(failed);
    }
}
