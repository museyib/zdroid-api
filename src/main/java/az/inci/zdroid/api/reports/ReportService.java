package az.inci.zdroid.api.reports;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.reports.PriceCheckRepository.PriceCheckResult;
import az.inci.zdroid.api.reports.ReportRepository.BrandTurnoverRow;
import az.inci.zdroid.api.reports.ReportRepository.CategorySalesRow;
import az.inci.zdroid.api.reports.ReportRepository.CustomerItemSalesRow;
import az.inci.zdroid.api.reports.ReportRepository.DeletedPickRow;
import az.inci.zdroid.api.reports.ReportRepository.MonthlyTargetRow;
import az.inci.zdroid.api.reports.ReportRepository.StockMovementRow;
import az.inci.zdroid.api.reports.ReportRepository.TurnoverRow;
import az.inci.zdroid.api.reports.ReportRepository.YearlyTargetRow;
import az.inci.zdroid.api.user.UserScope;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Sales-unit, stock and price reports of the legacy "Hesabatlar" menu; scope rules in
 * {@link ReportScopes}. A stock-movement warehouse must be one of the user's (own, order
 * warehouse, PARAM_WHS_LIST).
 */
@Service
public class ReportService {

    private final ReportRepository repo;
    private final PriceCheckRepository priceChecks;
    private final ReportScopes scopes;
    private final ZdroidProperties props;
    private final SalesRatioReport salesRatio;

    ReportService(ReportRepository repo, PriceCheckRepository priceChecks, ReportScopes scopes,
                  ZdroidProperties props, SalesRatioReport salesRatio) {
        this.repo = repo;
        this.priceChecks = priceChecks;
        this.scopes = scopes;
        this.props = props;
        this.salesRatio = salesRatio;
    }

    /** Replaces {@code getMenuItems}: the reports this user may open, in the legacy order. */
    public List<ReportEntry> available(CurrentUser user) {
        List<ReportEntry> list = new ArrayList<>(List.of(
                new ReportEntry("sales-unit-turnover", "Dövriyyə Analizi"),
                new ReportEntry("sales-targets-monthly", "Aylıq Hədəf Analizi"),
                new ReportEntry("sales-targets-yearly", "İllik Hədəf Analizi"),
                new ReportEntry("customer-balances", "BP Balans"),
                new ReportEntry("customer-transactions", "BP Əməliyyatları"),
                new ReportEntry("order-status", "Sifariş Statistikası"),
                new ReportEntry("open-requests", "Sorğu Statistikası"),
                new ReportEntry("customer-sales", "Satış Aktivliyi"),
                new ReportEntry("transfer-status", "Transfer Statistikası"),
                new ReportEntry("stock-movement", "İnventar Hərəkəti"),
                new ReportEntry("customer-category-sales", "Müştəri-Kateqoriya üzrə satış"),
                new ReportEntry("deleted-picks", "Yığımda silinmiş mallar")));
        // Shown in the app, narrowed to the user's units; a user without units would only get an error.
        if (salesRatio.enabled() && scopes.of(user).hasSalesUnits()) {
            list.add(new ReportEntry(SalesRatioReport.KEY, SalesRatioReport.TITLE));
        }
        if (props.permissions().isOrderApprover(user.userId())) {
            list.add(new ReportEntry("approvals", "Təsdiqləmələr"));
            list.add(new ReportEntry("exchange-items", "Mübadilədə olan mallar"));
            String web = props.webReports().comparativeGrowthOrNull();
            if (web != null) {
                list.add(new ReportEntry("comparative-growth", "Müqayisəli artım faizi", web));
            }
        }
        if (props.permissions().isCreditLimitEditor(user.userId())) {
            list.add(new ReportEntry("credit-limits", "Kredit limiti təyin et"));
        }
        return list;
    }

    public TurnoverReport turnover(CurrentUser user, String salesUnit, LocalDate from, LocalDate to) {
        ReportScopes.checkPeriod(from, to);
        String unit = scopes.singleUnit(scopes.withUnits(user), salesUnit);
        Map<String, UnitAccumulator> units = new LinkedHashMap<>();
        BigDecimal totalProfitPercent = BigDecimal.ZERO;
        for (TurnoverRow r : repo.turnoverByCategory(unit, from, to)) {
            totalProfitPercent = r.totalProfitPercent();
            units.computeIfAbsent(r.salesUnitCode(), k -> new UnitAccumulator(r)).add(r);
        }
        List<SalesUnitTurnover> rows = units.values().stream().map(UnitAccumulator::result).toList();
        BigDecimal cash = sum(rows, SalesUnitTurnover::cash);
        BigDecimal bank = sum(rows, SalesUnitTurnover::bank);
        BigDecimal sales = sum(rows, SalesUnitTurnover::sales);
        BigDecimal discount = sum(rows, SalesUnitTurnover::discount);
        BigDecimal profit = sum(rows, SalesUnitTurnover::profit);
        return new TurnoverReport(unit, from, to, rows,
                new TurnoverTotals(cash, bank, sales, discount, profit, totalProfitPercent));
    }

    public List<BrandTurnoverRow> turnoverByBrand(CurrentUser user, String salesUnit, LocalDate from, LocalDate to) {
        ReportScopes.checkPeriod(from, to);
        return repo.turnoverByBrand(scopes.singleUnit(scopes.withUnits(user), salesUnit), from, to);
    }

    public CategorySalesReport customerSalesByCategory(CurrentUser user, String customer, String salesUnit,
                                                      LocalDate from, LocalDate to) {
        ReportScopes.checkPeriod(from, to);
        UserScope s = scopes.withUnits(user);
        scopes.requireCustomer(s, customer);
        return new CategorySalesReport(customer, from, to,
                repo.customerSalesByCategory(customer, scopes.unitOrAll(s, salesUnit), from, to),
                repo.customerProfitPercent(customer, from, to));
    }

    public List<MonthlyTargetRow> monthlyTargets(CurrentUser user, int year, int month) {
        ReportScopes.checkYear(year);
        if (month < 1 || month > 12) {
            throw ApiException.badRequest("invalid_month", "Month must be 1-12.");
        }
        return repo.monthlyTargets(scopes.withUnits(user).salesUnitList(), year, month);
    }

    public List<YearlyTargetRow> yearlyTargets(CurrentUser user, String salesUnit, int year) {
        ReportScopes.checkYear(year);
        return repo.yearlyTargets(scopes.unitOrAll(scopes.withUnits(user), salesUnit), year);
    }

    public List<StockMovementRow> stockMovement(CurrentUser user, String itemCode, String warehouse,
                                                LocalDate from, LocalDate to) {
        ReportScopes.checkPeriod(from, to);
        UserScope s = scopes.of(user);
        String whs = warehouse == null || warehouse.isBlank() ? s.warehouse().trim() : warehouse.trim();
        if (whs.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_warehouse_configured",
                    "No warehouse is set for this user in the ERP (PARAM_WHS).");
        }
        if (!s.warehouses().contains(whs.toUpperCase(Locale.ROOT))) {
            throw ApiException.forbidden("warehouse_not_allowed", "This warehouse is not one of yours.");
        }
        return repo.stockMovement(itemCode.trim(), whs, from, to);
    }

    public List<DeletedPickRow> deletedPicks(CurrentUser user, String salesUnit, LocalDate from, LocalDate to) {
        ReportScopes.checkPeriod(from, to);
        return repo.deletedPicks(scopes.unitOrAll(scopes.withUnits(user), salesUnit), from, to);
    }

    public List<CustomerItemSalesRow> customerItemSales(CurrentUser user, String customer, String salesUnit,
                                                        LocalDate from, LocalDate to) {
        ReportScopes.checkPeriod(from, to);
        UserScope s = scopes.withUnits(user);
        scopes.requireCustomer(s, customer);
        return repo.customerItemSales(customer, scopes.unitOrAll(s, salesUnit), from, to);
    }

    /** Legacy {@code checkPrice}, with the price code from the user's settings rather than the app. */
    public PriceCheckResult checkPrice(CurrentUser user, String barcode, BigDecimal shelfPrice) {
        String priceCode = scopes.of(user).priceCode().trim();
        if (priceCode.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_price_code_configured",
                    "No price code is set for this user in the ERP (PARAM_PRICE_CODE).");
        }
        return priceChecks.check(barcode.trim(), priceCode, shelfPrice, user.userId(), user.deviceId());
    }

    private static <T> BigDecimal sum(List<T> rows, java.util.function.Function<T, BigDecimal> f) {
        return rows.stream().map(f).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Folds the per-category rows of one sales unit. Legacy's app took cash and profit from the first row only. */
    private static final class UnitAccumulator {
        private final TurnoverRow first;
        private BigDecimal cash = BigDecimal.ZERO;
        private BigDecimal bank = BigDecimal.ZERO;
        private BigDecimal sales = BigDecimal.ZERO;
        private BigDecimal discount = BigDecimal.ZERO;
        private final List<CategoryTurnover> categories = new ArrayList<>();

        UnitAccumulator(TurnoverRow first) {
            this.first = first;
        }

        void add(TurnoverRow r) {
            cash = cash.add(r.cash());
            bank = bank.add(r.bank());
            sales = sales.add(r.sales());
            discount = discount.add(r.discount());
            if (r.sales().signum() != 0 || r.discount().signum() != 0) {
                categories.add(new CategoryTurnover(r.category(), r.sales(), r.discount()));
            }
        }

        SalesUnitTurnover result() {
            return new SalesUnitTurnover(first.salesUnitCode(), first.salesUnitName(), cash, bank, sales, discount,
                    first.profit(), first.profitPercent(), List.copyOf(categories));
        }
    }

    /** @param url set for a web report the app opens in the browser instead of asking the API (legacy menu 515) */
    public record ReportEntry(String key, String title, String url) {

        public ReportEntry(String key, String title) {
            this(key, title, null);
        }
    }

    /** @param category null for sales of items without a category */
    public record CategoryTurnover(String category, BigDecimal sales, BigDecimal discount) {
    }

    /**
     * @param cash   cash collections (types 8, 9)
     * @param bank   bank collections with tax (types 19, 35)
     * @param sales  sales with tax, net of returns (types 17, 22, 27)
     * @param profit the ERP's profit (FN_SBE_SALE_PROFIT_HIER_BY_BP)
     */
    public record SalesUnitTurnover(String salesUnitCode, String salesUnitName, BigDecimal cash, BigDecimal bank,
                                    BigDecimal sales, BigDecimal discount, BigDecimal profit,
                                    BigDecimal profitPercent, List<CategoryTurnover> categories) {
    }

    public record TurnoverTotals(BigDecimal cash, BigDecimal bank, BigDecimal sales, BigDecimal discount,
                                 BigDecimal profit, BigDecimal profitPercent) {
    }

    public record TurnoverReport(String salesUnit, LocalDate from, LocalDate to, List<SalesUnitTurnover> salesUnits,
                                 TurnoverTotals totals) {
    }

    /** @param profitPercent the ERP's profit percent over all the customer's sales in the period */
    public record CategorySalesReport(String customer, LocalDate from, LocalDate to, List<CategorySalesRow> categories,
                                      BigDecimal profitPercent) {
    }
}
