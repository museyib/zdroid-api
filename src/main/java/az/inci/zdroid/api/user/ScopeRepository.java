package az.inci.zdroid.api.user;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Checks that values a client sends in a write request are ones this user may use. The legacy
 * service performed none of these checks.
 */
@Repository
public class ScopeRepository {

    private final JdbcClient jdbc;

    public ScopeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The sales unit is active and inside the user's SBE hierarchy. */
    public boolean salesUnitInScope(String salesUnitList, String salesUnit) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:roots, ''))
                        WHERE SBE_CODE = :sbe AND INACTIVE_FLAG = 0""")
                .param("roots", salesUnitList)
                .param("sbe", salesUnit)
                .query(Integer.class)
                .single() > 0;
    }

    /** Every sales unit code in the hierarchy under the given roots; none for an empty list. */
    public Set<String> salesUnitCodes(String salesUnitList) {
        return new HashSet<>(jdbc.sql("SELECT SBE_CODE FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:roots, ''))")
                .param("roots", salesUnitList)
                .query(String.class)
                .list());
    }

    /** The customer is assigned to at least one sales unit in the user's hierarchy. */
    public boolean customerInScope(String salesUnitList, String customerCode) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM SBE_BP S
                        INNER JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:roots, '')) H ON H.SBE_CODE = S.SBE_CODE
                        WHERE S.BP_CODE = :bp""")
                .param("roots", salesUnitList)
                .param("bp", customerCode)
                .query(Integer.class)
                .single() > 0;
    }

    public boolean warehouseActive(String warehouseCode) {
        return jdbc.sql("SELECT COUNT(*) FROM WHS_MASTER WHERE WHS_CODE = :whs AND INACTIVE_FLAG = 0")
                .param("whs", warehouseCode)
                .query(Integer.class)
                .single() > 0;
    }

    /**
     * Which of the given item codes exist in INV_MASTER. Queried in chunks: SQL Server allows at
     * most 2100 parameters per statement, and a stock count can have thousands of lines.
     */
    public Set<String> existingItemCodes(Collection<String> codes) {
        Set<String> found = new HashSet<>();
        List<String> all = List.copyOf(codes);
        for (int i = 0; i < all.size(); i += ITEM_CHUNK) {
            found.addAll(jdbc.sql("SELECT INV_CODE FROM INV_MASTER WHERE INV_CODE IN (:codes)")
                    .param("codes", all.subList(i, Math.min(i + ITEM_CHUNK, all.size())))
                    .query(String.class)
                    .list());
        }
        return found;
    }

    static final int ITEM_CHUNK = 1000;
}
