package az.inci.zdroid.api.masterdata;

import az.inci.zdroid.api.common.Sql;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-only reference data from the ERP. Queries match the legacy actions they replace. */
@Repository
public class MasterDataRepository {

    private final JdbcClient jdbc;

    public MasterDataRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Legacy {@code getWhsList}. */
    public List<Warehouse> findActiveWarehouses(List<String> excluded) {
        String sql = "SELECT WHS_CODE, WHS_NAME FROM WHS_MASTER WHERE INACTIVE_FLAG = 0"
                + (excluded.isEmpty() ? "" : " AND WHS_CODE NOT IN (:excluded)")
                + " ORDER BY WHS_CODE";
        JdbcClient.StatementSpec spec = jdbc.sql(sql);
        if (!excluded.isEmpty()) {
            spec = spec.param("excluded", excluded);
        }
        return spec.query((rs, n) -> new Warehouse(rs.getString(1), rs.getString(2))).list();
    }

    /** Legacy {@code sbelist}: the active sales units under the given roots, ordered by hierarchy level. */
    public List<SalesUnit> findSalesUnitHierarchy(String rootList) {
        return jdbc.sql("""
                        SELECT SBE_CODE, SBE_NAME
                        FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:roots, ''))
                        WHERE INACTIVE_FLAG = 0
                        ORDER BY LEVEL, SBE_NAME""")
                .param("roots", rootList)
                .query((rs, n) -> new SalesUnit(rs.getString(1), rs.getString(2)))
                .list();
    }

    /** Legacy {@code getExRates}. Both ends inclusive. */
    public List<ExchangeRate> findExchangeRates(LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        SELECT EX_RATE_DATE, CURR_CODE, BASE_CURR_CODE, EX_RATE, EX_RATE_CODE
                        FROM EX_RATE
                        WHERE EX_RATE_DATE >= :from AND EX_RATE_DATE < :toExclusive
                        ORDER BY EX_RATE_DATE""")
                .param("from", from)
                .param("toExclusive", to.plusDays(1))
                .query((rs, n) -> new ExchangeRate(
                        Sql.localDate(rs, 1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getBigDecimal(4),
                        rs.getString(5)))
                .list();
    }

    public record Warehouse(String code, String name) {
    }

    public record SalesUnit(String code, String name) {
    }

    public record ExchangeRate(LocalDate date, String currency, String baseCurrency, BigDecimal rate, String rateCode) {
    }
}
