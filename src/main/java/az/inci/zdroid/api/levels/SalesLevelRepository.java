package az.inci.zdroid.api.levels;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** What an item's sales level depends on: its group, producer, brand and cost. */
@Repository
public class SalesLevelRepository {

    private final JdbcClient jdbc;

    public SalesLevelRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Per item code in upper case; unknown items are left out. At most 2000 codes (SQL Server's parameter limit). */
    public Map<String, LevelItem> findItems(Collection<String> itemCodes, String costPriceCode) {
        Map<String, LevelItem> result = new HashMap<>();
        if (itemCodes.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT M.INV_CODE, G.INV_GROUP_DESC, P.PRODUCER_NAME, M.INV_BRAND_CODE,
                               (SELECT MAX(L.PRICE) FROM PRICE_LIST L
                                WHERE L.INV_CODE = M.INV_CODE AND L.PRICE_CODE = :cost)
                        FROM INV_MASTER M
                        LEFT JOIN INV_GROUP G ON G.INV_GROUP_ID = M.INV_GROUP_ID
                        LEFT JOIN INV_PRODUCER P ON P.PRODUCER_CODE = M.PRODUCER_CODE
                        WHERE M.INV_CODE IN (:codes)""")
                .param("cost", costPriceCode)
                .param("codes", itemCodes)
                .query((rs, n) -> new LevelItem(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5)))
                .list()
                .forEach(i -> result.put(i.itemCode().trim().toUpperCase(Locale.ROOT), i));
        return result;
    }

    /** @param unitCost null if the item has no price in the cost price list */
    public record LevelItem(String itemCode, String group, String producer, String brand, BigDecimal unitCost) {
    }
}
