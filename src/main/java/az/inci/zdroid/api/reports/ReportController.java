package az.inci.zdroid.api.reports;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.reports.CustomerReportRepository.CreditMemoRequest;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerBalance;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerDocument;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerLocation;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerTransaction;
import az.inci.zdroid.api.reports.CustomerReportRepository.DeliveryStatusRow;
import az.inci.zdroid.api.reports.CustomerReportRepository.ExchangeItem;
import az.inci.zdroid.api.reports.CustomerReportRepository.OrderStatusRow;
import az.inci.zdroid.api.reports.CustomerReportRepository.ReturnableSale;
import az.inci.zdroid.api.reports.CustomerReportService.AccountReport;
import az.inci.zdroid.api.reports.CustomerReportService.DocumentReport;
import az.inci.zdroid.api.reports.PriceCheckRepository.PriceCheckResult;
import az.inci.zdroid.api.reports.ReportRepository.BrandTurnoverRow;
import az.inci.zdroid.api.reports.ReportRepository.CustomerItemSalesRow;
import az.inci.zdroid.api.reports.ReportRepository.DeletedPickRow;
import az.inci.zdroid.api.reports.ReportRepository.MonthlyTargetRow;
import az.inci.zdroid.api.reports.ReportRepository.StockMovementRow;
import az.inci.zdroid.api.reports.ReportRepository.YearlyTargetRow;
import az.inci.zdroid.api.reports.ReportService.CategorySalesReport;
import az.inci.zdroid.api.reports.ReportService.ReportEntry;
import az.inci.zdroid.api.reports.ReportService.TurnoverReport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only reports (legacy "Hesabatlar" menu and the customer screens), plus the shelf price
 * check. Periods are inclusive dates, at most a year. A {@code salesUnit} parameter is optional and
 * must be one of the caller's; without it the caller's whole hierarchy is used.
 */
@Tag(name = "Reports")
@RestController
@RequestMapping("/api/v1")
public class ReportController {

    private final ReportService reports;
    private final CustomerReportService customers;
    private final SalesRatioReport salesRatio;

    public ReportController(ReportService reports, CustomerReportService customers, SalesRatioReport salesRatio) {
        this.reports = reports;
        this.customers = customers;
        this.salesRatio = salesRatio;
    }

    @Operation(summary = "Reports the caller may open (replaces getMenuItems)")
    @GetMapping("/reports")
    public List<ReportEntry> available(@AuthenticationPrincipal Jwt jwt) {
        return reports.available(CurrentUser.from(jwt));
    }

    // --- sales ratio web report ----------------------------------------------------------------

    @Operation(summary = "Satış əmsal hesabatı: the web report as a page, with only the caller's sales units")
    @GetMapping("/reports/sales-ratio")
    public ResponseEntity<String> salesRatio(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(new MediaType(MediaType.TEXT_HTML, java.nio.charset.StandardCharsets.UTF_8))
                .body(salesRatio.page(CurrentUser.from(jwt)));
    }

    @Operation(summary = "Satış əmsal hesabatı: one of the caller's sales units' product details, loaded by the page")
    @GetMapping("/reports/sales-ratio/products/{code}")
    public ResponseEntity<String> salesRatioProducts(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
                .body(salesRatio.products(CurrentUser.from(jwt), code));
    }

    // --- sales units --------------------------------------------------------------------------

    @Operation(summary = "Collections, sales and profit per sales unit and item category (sbeturnover)")
    @GetMapping("/reports/sales-unit-turnover")
    public TurnoverReport turnover(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String salesUnit,
                                   @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                   @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return reports.turnover(CurrentUser.from(jwt), salesUnit, from, to);
    }

    @Operation(summary = "Sales per sales unit, producer and brand (sbeturnoverextended)")
    @GetMapping("/reports/sales-unit-turnover/by-brand")
    public List<BrandTurnoverRow> turnoverByBrand(@AuthenticationPrincipal Jwt jwt,
                                                  @RequestParam(required = false) String salesUnit,
                                                  @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                                  @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return reports.turnoverByBrand(CurrentUser.from(jwt), salesUnit, from, to);
    }

    @Operation(summary = "Collections against targets per sales unit for a month (getSbeTargetReport)")
    @GetMapping("/reports/sales-targets/monthly")
    public List<MonthlyTargetRow> monthlyTargets(@AuthenticationPrincipal Jwt jwt, @RequestParam int year,
                                                 @RequestParam int month) {
        return reports.monthlyTargets(CurrentUser.from(jwt), year, month);
    }

    @Operation(summary = "Collections against targets per month of a year (getSingleSbeTargetReport)")
    @GetMapping("/reports/sales-targets/yearly")
    public List<YearlyTargetRow> yearlyTargets(@AuthenticationPrincipal Jwt jwt, @RequestParam int year,
                                               @RequestParam(required = false) String salesUnit) {
        return reports.yearlyTargets(CurrentUser.from(jwt), salesUnit, year);
    }

    @Operation(summary = "Order lines deleted while picking (getDeletedInvPickReport)")
    @GetMapping("/reports/deleted-picks")
    public List<DeletedPickRow> deletedPicks(@AuthenticationPrincipal Jwt jwt,
                                             @RequestParam(required = false) String salesUnit,
                                             @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                             @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return reports.deletedPicks(CurrentUser.from(jwt), salesUnit, from, to);
    }

    @Operation(summary = "Customer balances and turnover per sales unit (bpbalance)")
    @GetMapping("/reports/customer-balances")
    public List<CustomerBalance> customerBalances(@AuthenticationPrincipal Jwt jwt,
                                                  @RequestParam(required = false) String salesUnit,
                                                  @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                                  @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return customers.balances(CurrentUser.from(jwt), salesUnit, from, to);
    }

    @Operation(summary = "Sale orders per customer by status and pick status (bporderstatus)")
    @GetMapping("/reports/order-status")
    public List<OrderStatusRow> orderStatus(@AuthenticationPrincipal Jwt jwt,
                                            @RequestParam(required = false) String salesUnit) {
        return customers.orderStatus(CurrentUser.from(jwt), salesUnit);
    }

    @Operation(summary = "Deliveries in progress per customer (sbeDelivers)")
    @GetMapping("/reports/delivery-status")
    public List<DeliveryStatusRow> deliveryStatus(@AuthenticationPrincipal Jwt jwt,
                                                  @RequestParam(required = false) String salesUnit) {
        return customers.deliveryStatus(CurrentUser.from(jwt), salesUnit);
    }

    @Operation(summary = "Items customers hold on exchange (getBpInvExchReport); order approvers only")
    @GetMapping("/reports/exchange-items")
    public List<ExchangeItem> exchangeItems(@AuthenticationPrincipal Jwt jwt) {
        return customers.exchangeItems(CurrentUser.from(jwt));
    }

    // --- one customer -------------------------------------------------------------------------

    @Operation(summary = "A customer's balance, credit limit and targets per sales unit (bpTurnoverData)")
    @GetMapping("/reports/customers/{code}/account")
    public AccountReport account(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                 @RequestParam(required = false) String salesUnit,
                                 @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                 @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return customers.account(CurrentUser.from(jwt), code, salesUnit, from, to);
    }

    @Operation(summary = "A customer's transactions with running balance (getBpTrxList)")
    @GetMapping("/reports/customers/{code}/transactions")
    public List<CustomerTransaction> transactions(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                                  @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                                  @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to,
                                                  @RequestParam(required = false) String item,
                                                  @RequestParam(name = "type", required = false) List<Integer> types) {
        return customers.transactions(CurrentUser.from(jwt), code, from, to, item, types);
    }

    @Operation(summary = "Transactions of all the user's customers, narrowed by item or type (getBpTrxList without bpcode)")
    @GetMapping("/reports/customer-transactions")
    public List<CustomerTransaction> allTransactions(@AuthenticationPrincipal Jwt jwt,
                                                     @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                                     @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to,
                                                     @RequestParam(required = false) String item,
                                                     @RequestParam(name = "type", required = false) List<Integer> types) {
        return customers.transactions(CurrentUser.from(jwt), null, from, to, item, types);
    }

    @Operation(summary = "A customer's sales per item category, with profit percent (bpCategorySale)")
    @GetMapping("/reports/customers/{code}/category-sales")
    public CategorySalesReport categorySales(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                             @RequestParam(required = false) String salesUnit,
                                             @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                             @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return reports.customerSalesByCategory(CurrentUser.from(jwt), code, salesUnit, from, to);
    }

    @Operation(summary = "A customer's invoiced items (getsalesactivity)")
    @GetMapping("/reports/customers/{code}/item-sales")
    public List<CustomerItemSalesRow> itemSales(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                                @RequestParam(required = false) String salesUnit,
                                                @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                                @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return reports.customerItemSales(CurrentUser.from(jwt), code, salesUnit, from, to);
    }

    @Operation(summary = "A customer's approved, unused credit-memo requests (bpOpenCreditMemoRequests)")
    @GetMapping("/reports/customers/{code}/open-credit-memo-requests")
    public List<CreditMemoRequest> creditMemoRequests(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                                      @RequestParam(required = false) String salesUnit) {
        return customers.openCreditMemoRequests(CurrentUser.from(jwt), code, salesUnit);
    }

    @Operation(summary = "A customer's open sale orders (bpOpenDocs)")
    @GetMapping("/reports/customers/{code}/open-orders")
    public List<CustomerDocument> openOrders(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return customers.openOrders(CurrentUser.from(jwt), code);
    }

    @Operation(summary = "A customer's deliveries in progress (bpDelivers)")
    @GetMapping("/reports/customers/{code}/deliveries")
    public List<CustomerDocument> deliveries(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return customers.deliveries(CurrentUser.from(jwt), code);
    }

    @Operation(summary = "A document with its lines (getdoc, getDoc, getDocForPrint, getOrderForStatsByNo)")
    @GetMapping("/reports/documents/{trxNo}")
    public DocumentReport document(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return customers.document(CurrentUser.from(jwt), trxNo);
    }

    // --- customer screens ---------------------------------------------------------------------

    @Operation(summary = "Past sales a return of the quantity can refer to (getTrxForReturn)")
    @GetMapping("/customers/{code}/returnable-sales")
    public List<ReturnableSale> returnableSales(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                                @RequestParam String item, @RequestParam BigDecimal quantity) {
        return customers.returnableSales(CurrentUser.from(jwt), code, item, quantity);
    }

    @Operation(summary = "Delivery-point coordinates of all the caller's customers (one call, not one per row)")
    @GetMapping("/customers/locations")
    public List<CustomerLocation> locations(@AuthenticationPrincipal Jwt jwt) {
        return customers.locations(CurrentUser.from(jwt));
    }

    @Operation(summary = "A customer's delivery-point coordinates (getCustomerLocation); nulls when none")
    @GetMapping("/customers/{code}/location")
    public CustomerLocation location(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return customers.location(CurrentUser.from(jwt), code);
    }

    // --- stock and prices ---------------------------------------------------------------------

    @Operation(summary = "An item's movements in one of the caller's warehouses (invMvmnt)")
    @GetMapping("/reports/stock-movement")
    public List<StockMovementRow> stockMovement(@AuthenticationPrincipal Jwt jwt, @RequestParam String item,
                                                @RequestParam(required = false) String warehouse,
                                                @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
                                                @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return reports.stockMovement(CurrentUser.from(jwt), item, warehouse, from, to);
    }

    /**
     * Compares a shelf price with the store's price list and logs the check (SP_CHECK_PRICE), so this
     * is a POST. Store users (RET...) only: the procedure refuses others.
     */
    @Operation(summary = "Check a shelf price (checkPrice)")
    @PostMapping("/price-checks")
    public PriceCheckResult checkPrice(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PriceCheck body) {
        return reports.checkPrice(CurrentUser.from(jwt), body.barcode(), body.price());
    }

    public record PriceCheck(@NotBlank @Size(max = 50) String barcode,
                             @NotNull @DecimalMin("0") @Digits(integer = 15, fraction = 4) BigDecimal price) {
    }
}
