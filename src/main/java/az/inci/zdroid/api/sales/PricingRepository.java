package az.inci.zdroid.api.sales;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Prices as the ERP's catalog procedure (SP_TRANSFORM_PRICE_LIST_ALL) gives them to the device:
 * per item and price code the highest PRICE_LIST price and maximum discount, and the M01 price
 * ("Maya dəyəri", cost value) as unit cost. Like the procedure, rows are not filtered by company or
 * the inactive flag.
 */
@Repository
public class PricingRepository {

    private static final int CHUNK = 1000;

    private final JdbcClient jdbc;

    public PricingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The customer's general price code (BP_PRICE without item, group or brand), as the customer list shows it. */
    public Optional<String> customerPriceCode(String customerCode) {
        return jdbc.sql("""
                        SELECT TOP 1 PRICE_CODE FROM BP_PRICE
                        WHERE BP_CODE = :bp AND INV_CODE IS NULL AND INV_QUOTA_CODE IS NULL AND INV_CATEGORY_ID IS NULL
                          AND INV_GROUP_ID IS NULL AND INV_BRAND_CODE IS NULL
                        ORDER BY PRICE_CODE""")
                .param("bp", customerCode)
                .query(String.class)
                .optional()
                .map(String::trim);
    }

    /** Price data per item code (upper case); items without any PRICE_LIST row get nulls. */
    public Map<String, ItemPrice> findPrices(List<String> itemCodes, String priceCode) {
        Map<String, ItemPrice> result = new HashMap<>();
        List<String> codes = new ArrayList<>(itemCodes);
        for (int i = 0; i < codes.size(); i += CHUNK) {
            jdbc.sql("""
                            SELECT M.INV_CODE,
                                   (SELECT MAX(P.PRICE) FROM PRICE_LIST P WHERE P.INV_CODE = M.INV_CODE AND P.PRICE_CODE = :pc),
                                   (SELECT MAX(P.MAX_DISCOUNT_RATIO) FROM PRICE_LIST P WHERE P.INV_CODE = M.INV_CODE AND P.PRICE_CODE = :pc),
                                   (SELECT MAX(P.PRICE) FROM PRICE_LIST P WHERE P.INV_CODE = M.INV_CODE AND P.PRICE_CODE = 'M01')
                            FROM INV_MASTER M
                            WHERE M.INV_CODE IN (:codes)""")
                    .param("pc", priceCode == null ? "" : priceCode)
                    .param("codes", codes.subList(i, Math.min(i + CHUNK, codes.size())))
                    .query((rs, n) -> new ItemPrice(rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3),
                            rs.getBigDecimal(4)))
                    .list()
                    .forEach(p -> result.put(p.itemCode().toUpperCase(Locale.ROOT), p));
        }
        return result;
    }

    /**
     * @param listPrice   price for the customer's price code, null if the item has none
     * @param maxDiscount allowed discount in percent, null if not set
     * @param unitCost    M01 price, null if the item has none
     */
    public record ItemPrice(String itemCode, BigDecimal listPrice, BigDecimal maxDiscount, BigDecimal unitCost) {
    }
}
