package az.inci.zdroid.api.dbcheck;

import static org.assertj.core.api.Assertions.assertThat;

import az.inci.zdroid.api.auth.BmsUserRepository;
import az.inci.zdroid.api.catalog.CatalogRepository;
import az.inci.zdroid.api.common.IdempotencyStore;
import az.inci.zdroid.api.common.UserStagingLock;
import az.inci.zdroid.api.counts.StockCountDtos.CountStatus;
import az.inci.zdroid.api.counts.StockCountDtos.CountedItem;
import az.inci.zdroid.api.counts.StockCountRepository;
import az.inci.zdroid.api.counts.StockCountRepository.CountHeader;
import az.inci.zdroid.api.customers.CustomerAccountRepository;
import az.inci.zdroid.api.customers.CustomerRepository;
import az.inci.zdroid.api.invoices.EInvoiceRequestRepository;
import az.inci.zdroid.api.labels.LabelPrintRepository;
import az.inci.zdroid.api.documents.DocumentLockRepository;
import az.inci.zdroid.api.masterdata.MasterDataRepository;
import az.inci.zdroid.api.orders.SaleOrderRepository;
import az.inci.zdroid.api.payments.PaymentDtos.InvoiceAllocation;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentKind;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentRequest;
import az.inci.zdroid.api.payments.PaymentRepository;
import az.inci.zdroid.api.reports.CustomerReportRepository;
import az.inci.zdroid.api.reports.CustomerReportRepository.DocumentKind;
import az.inci.zdroid.api.reports.PriceCheckRepository;
import az.inci.zdroid.api.reports.ReportRepository;
import az.inci.zdroid.api.requests.SaleRequestRepository;
import az.inci.zdroid.api.sales.PricingRepository;
import az.inci.zdroid.api.sales.SalesDocumentDtos.Line;
import az.inci.zdroid.api.sales.SalesDocumentDtos.PayMethod;
import az.inci.zdroid.api.sales.SalesDocumentDtos.SalesDocumentRequest;
import az.inci.zdroid.api.sales.SalesDocumentRepository;
import az.inci.zdroid.api.sales.SalesDocumentType;
import az.inci.zdroid.api.transfers.TransferDocumentRepository;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.CopyStep;
import az.inci.zdroid.api.transfers.TransferLineRepository;
import az.inci.zdroid.api.transfers.TransferStage;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.WarehouseTransferRequest;
import az.inci.zdroid.api.transfers.WarehouseTransferRepository;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserParamsRepository;
import az.inci.zdroid.api.user.UserScope;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Checks the API's SQL against a real ERP database, changing nothing:
 * <ul>
 *   <li>every read query runs for real, inside one transaction that is rolled back;</li>
 *   <li>every write statement is only compiled (see {@link CompileOnlyDataSource}), and the
 *       procedures it calls are compared with their parameter lists.</li>
 * </ul>
 * Opt-in, uses the normal configuration (.env / ZDROID_DB_*):
 * {@code mvnw test -Dtest=ErpDatabaseCheck -Dzdroid.dbcheck=true [-Dzdroid.dbcheck.user=U1]}.
 * The report goes to target/erp-db-check.txt.
 */
@SpringBootTest(properties = "spring.flyway.enabled=false")
@EnabledIfSystemProperty(named = "zdroid.dbcheck", matches = "true")
class ErpDatabaseCheck {

    private static final String NONE = "__DBCHECK_NONE__";

    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager txManager;
    @Autowired JdbcClient jdbc;
    @Autowired BmsUserRepository users;
    @Autowired UserParamsRepository userParams;
    @Autowired ScopeRepository scopes;
    @Autowired MasterDataRepository masterData;
    @Autowired CatalogRepository catalog;
    @Autowired CustomerRepository customers;
    @Autowired PricingRepository pricing;
    @Autowired az.inci.zdroid.api.levels.SalesLevelRepository salesLevels;
    @Autowired StockCountRepository counts;
    @Autowired PaymentRepository payments;
    @Autowired WarehouseTransferRepository whsTransfers;
    @Autowired DocumentLockRepository locks;
    @Autowired SaleOrderRepository saleOrders;
    @Autowired SaleRequestRepository saleRequests;
    @Autowired TransferDocumentRepository transfers;
    @Autowired TransferLineRepository transferLines;
    @Autowired ReportRepository reports;
    @Autowired CustomerReportRepository customerReports;
    @Autowired UserStagingLock stagingLock;
    @Autowired IdempotencyStore idempotency;

    private final List<String> report = new ArrayList<>();
    private int failures;

    @Test
    void check() throws IOException {
        line("ERP database check, " + LocalDateTime.now());
        line("Database: " + jdbc.sql("SELECT DB_NAME() + ' on ' + @@SERVERNAME + ' (' + CAST(SERVERPROPERTY('ProductVersion') AS NVARCHAR(50)) + ')'")
                .query(String.class).single());
        StringBuilder data = new StringBuilder("Rows:");
        for (String table : List.of("BMS_USER", "BMS_USER_TERM_PARAMS", "BMS_FORM", "WHS_MASTER", "INV_MASTER",
                "INV_BARCODE", "BP_MASTER", "SBE_MASTER", "ORD_DOC", "REQ_DOC", "OINV_DOC", "RINV_DOC", "INV_DOC",
                "WHS_DOC")) {
            String n = sample("SELECT CAST(COUNT_BIG(*) AS NVARCHAR(20)) FROM " + table);
            data.append(' ').append(table).append('=').append(n == null ? "?" : n);
        }
        line(data.toString());
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            reads();
        });
        writes();
        line("");
        line(failures == 0 ? "RESULT: all checks passed" : "RESULT: " + failures + " problem(s)");
        Path out = Path.of("target", "erp-db-check.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, report);
        System.out.println(String.join(System.lineSeparator(), report));
        assertThat(failures).as("problems found, see " + out.toAbsolutePath()).isZero();
    }

    // --- reads -------------------------------------------------------------------------------

    private void reads() {
        String user = Optional.ofNullable(System.getProperty("zdroid.dbcheck.user")).filter(s -> !s.isBlank())
                .or(() -> Optional.ofNullable(sample("""
                        SELECT TOP 1 W.USER_ID FROM BMS_USER_TERM_PARAMS W
                        JOIN BMS_USER_TERM_PARAMS M ON M.USER_ID = W.USER_ID AND M.PARAM_NAME = 'PARAM_MANAGER'
                                                    AND ISNULL(M.PARAM_VALUE, '') <> ''
                        WHERE W.PARAM_NAME = 'PARAM_WHS' AND ISNULL(W.PARAM_VALUE, '') <> ''
                        ORDER BY W.USER_ID""")))
                .or(() -> Optional.ofNullable(sample("SELECT TOP 1 USER_ID FROM BMS_USER ORDER BY USER_ID")))
                .orElse(null);
        UserScope s = UserScope.fromParams(user == null ? Map.of() : userParams.findParamValues(user));
        String whs = s.warehouse().isBlank() ? s.catalogWarehouse() : s.warehouse().trim();
        line("");
        line("Sample user: " + user + "  company=" + s.company() + " warehouse=" + s.warehouse()
                + " orderWarehouse=" + s.orderWarehouse() + " salesUnits=" + s.salesUnitList());
        line("");
        line("== Read queries (run for real, rolled back) ==");
        String u = user == null ? NONE : user;
        LocalDate today = LocalDate.now();

        read("users.credentialsValid", () -> users.credentialsValid(u, "wrong-password"));
        read("users.isActiveTerminalUser", () -> users.isActiveTerminalUser(u));
        // SP_GET_USER_TERM_PARAMS inserts default rows for the user, so only for a real user (rolled back anyway).
        if (user != null) {
            read("userParams.findTerminalParams", () -> userParams.findTerminalParams(u));
        }
        read("userParams.findParamValues", () -> userParams.findParamValues(u));
        read("scope.salesUnitInScope", () -> scopes.salesUnitInScope(s.salesUnitList(), NONE));
        read("scope.customerInScope", () -> scopes.customerInScope(s.salesUnitList(), NONE));
        read("scope.warehouseActive", () -> scopes.warehouseActive(whs));
        // FN_GET_SBE_HIERARCHY_FROM_LIST('') returns every sales unit; every call must guard against it.
        String anyUnit = orNone(sample("SELECT TOP 1 SBE_CODE FROM SBE_MASTER WHERE INACTIVE_FLAG = 0 ORDER BY SBE_CODE"));
        String anyBp = orNone(sample("SELECT TOP 1 BP_CODE FROM SBE_BP ORDER BY BP_CODE"));
        String anyRequest = orNone(sample("SELECT TOP 1 TRX_NO FROM REQ_DOC WHERE TRX_TYPE_ID = 31 ORDER BY TRX_ID DESC"));
        expect("guard: empty unit list has no units", () -> scopes.salesUnitCodes("").isEmpty() && scopes.salesUnitCodes(" ").isEmpty());
        expect("guard: empty unit list puts no unit in scope", () -> !scopes.salesUnitInScope("", anyUnit));
        expect("guard: empty unit list puts no customer in scope", () -> !scopes.customerInScope("", anyBp));
        expect("guard: no units and another warehouse sees no request", () -> saleRequests.findVisible(anyRequest, NONE, "").isEmpty());
        expect("guard: no units sees no sales units", () -> masterData.findSalesUnitHierarchy("").isEmpty());
        String item = orNone(sample("SELECT TOP 1 INV_CODE FROM INV_MASTER ORDER BY INV_CODE"));
        read("scope.existingItemCodes", () -> scopes.existingItemCodes(List.of(item, NONE)));

        read("masterData.findActiveWarehouses", () -> masterData.findActiveWarehouses(List.of("07")));
        read("masterData.findSalesUnitHierarchy", () -> masterData.findSalesUnitHierarchy(s.salesUnitList()));
        read("masterData.findExchangeRates", () -> masterData.findExchangeRates(today.minusDays(30), today));

        read("catalog.databaseNow", () -> catalog.databaseNow());
        read("catalog.findDocumentsBlockingCatalog", () -> catalog.findDocumentsBlockingCatalog(whs));
        read("catalog.loadCatalog (SP_TRANSFORM_PRICE_LIST_ALL)",
                () -> catalog.loadCatalog(s.salesUnitList(), s.company(), whs, null, null).rows());
        read("catalog.findAllBarcodes", () -> catalog.findAllBarcodes());
        read("catalog.findItemStock", () -> catalog.findItemStock(item, List.of(whs)));
        read("catalog.findStock", () -> catalog.findStock(List.of(whs)));
        read("catalog.pricesChangedSince", () -> catalog.pricesChangedSince(LocalDateTime.now().minusDays(1)));
        read("catalog.stockAdjustedSince", () -> catalog.stockAdjustedSince(whs, LocalDateTime.now().minusDays(1)));

        String customer = orNone(sample("SELECT TOP 1 BP_CODE FROM BP_PRICE ORDER BY BP_CODE"));
        read("pricing.customerPriceCode", () -> pricing.customerPriceCode(customer));
        read("pricing.findPrices", () -> pricing.findPrices(List.of(item, NONE), "P01"));
        read("salesLevels.findItems", () -> salesLevels.findItems(List.of(item, NONE), "M03"));
        read("customers.findCustomers",() -> customers.findCustomers(s.company(), s.salesUnitList()));
        read("customers.findOpenInvoices", () -> customers.findOpenInvoices(s.salesUnitList()));

        read("counts.findAssigned", () -> counts.findAssigned(u, today.minusYears(1), today, null, 0, 50));
        read("counts.findAssigned (search)", () -> counts.findAssigned(u, today.minusYears(1), today, "a_%", 0, 50));
        String count = orNone(sample("SELECT TOP 1 TRX_NO FROM WHS_DOC WHERE TRX_TYPE_ID = 7 ORDER BY TRX_ID DESC"));
        read("counts.findHeader", () -> counts.findHeader(u, count));
        read("counts.findLines", () -> counts.findLines(count));

        read("payments.findSummary", () -> payments.findSummary(u, today.minusDays(30), today));
        read("payments.findDetails", () -> payments.findDetails(u, today.minusDays(30), today, null, null));
        read("warehouseTransfers.findAmountLimit", () -> whsTransfers.findAmountLimit(whs));

        String order = orNone(sample("SELECT TOP 1 TRX_NO FROM ORD_DOC WHERE TRX_TYPE_ID = 3 ORDER BY TRX_ID DESC"));
        String orderLine = sample("SELECT TOP 1 CAST(TRX_ID AS NVARCHAR(30)) FROM OINV_TRX WHERE TRX_NO = '" + order.replace("'", "''") + "'");
        long orderLineId = orderLine == null ? -1 : Long.parseLong(orderLine);
        read("locks.findLocks", () -> locks.findLocks(order, true));
        read("saleOrders.findAwaitingApproval", () -> saleOrders.findAwaitingApproval());
        read("saleOrders.findHeader", () -> saleOrders.findHeader(order));
        read("saleOrders.findLines", () -> saleOrders.findLines(order));
        read("saleOrders.findLineItem", () -> saleOrders.findLineItem(order, orderLineId));
        read("saleOrders.countLines", () -> saleOrders.countLines(order));
        read("saleOrders.formId", () -> saleOrders.formId());

        String request = orNone(sample("SELECT TOP 1 TRX_NO FROM REQ_DOC WHERE TRX_TYPE_ID = 31 AND REC_STATUS = 3 ORDER BY TRX_ID DESC"));
        read("saleRequests.findOpen", () -> saleRequests.findOpen(whs, s.salesUnitList()));
        read("saleRequests.findVisible", () -> saleRequests.findVisible(request, whs, s.salesUnitList()));
        read("saleRequests.findOpenLines", () -> saleRequests.findOpenLines(request));
        read("saleRequests.findOpenLineItem", () -> saleRequests.findOpenLineItem(request, -1));
        read("saleRequests.countOpenLines", () -> saleRequests.countOpenLines(request));

        read("transfers.findForWarehouse (status list)", () -> transfers.findForWarehouse(s.company().trim(), whs));
        read("transfers.findOrdersAwaitingApproval", () -> transfers.findOrdersAwaitingApproval());
        for (TransferStage stage : TransferStage.values()) {
            String doc = orNone(sample("SELECT TOP 1 TRX_NO FROM " + stage.headerTable()
                    + " WHERE TRX_TYPE_ID = " + stage.trxTypeId() + " ORDER BY TRX_ID DESC"));
            read("transfers.findForWarehouse (" + stage + " " + doc + ")",
                    () -> transfers.findForWarehouse(doc, s.company().trim(), whs));
            read("transfers.formId(" + stage + ")", () -> transfers.formId(stage));
            read("transferLines.findLines(" + stage + ")", () -> transferLines.findLines(stage, doc));
            read("transferLines.findLine(" + stage + ")", () -> transferLines.findLine(stage, doc, -1));
            read("transferLines.countLines(" + stage + ")", () -> transferLines.countLines(stage, doc));
            if (stage == TransferStage.ORDER) {
                read("transfers.findOrder", () -> transfers.findOrder(doc));
            }
        }

        // Reports. Never an empty unit list: FN_GET_SBE_HIERARCHY_FROM_LIST('') means every unit.
        String units = s.hasSalesUnits() ? String.join(",", s.salesUnits())
                : orNone(sample("SELECT TOP 1 SBE_CODE FROM SBE_MASTER ORDER BY SBE_CODE"));
        String unit = units.split(",")[0];
        String company = s.company().isBlank() ? "1000" : s.company().trim();
        LocalDate monthAgo = today.minusDays(30);
        read("reports.turnoverByCategory", () -> reports.turnoverByCategory(unit, monthAgo, today));
        read("reports.turnoverByBrand", () -> reports.turnoverByBrand(unit, monthAgo, today));
        read("reports.customerSalesByCategory", () -> reports.customerSalesByCategory(customer, units, monthAgo, today));
        read("reports.customerProfitPercent", () -> reports.customerProfitPercent(customer, monthAgo, today));
        read("reports.monthlyTargets", () -> reports.monthlyTargets(units, today.getYear(), today.getMonthValue()));
        read("reports.yearlyTargets", () -> reports.yearlyTargets(units, today.getYear()));
        read("reports.stockMovement (SP_INV_MVMNT_BY_TRX)", () -> reports.stockMovement(item, whs, monthAgo, today));
        read("reports.deletedPicks (SP_DELETED_INVENTORY_BY_DETAILS_FOR_STORE)", () -> reports.deletedPicks(units, monthAgo, today));
        read("reports.customerItemSales", () -> reports.customerItemSales(customer, units, monthAgo, today));
        read("customerReports.balances", () -> customerReports.balances(units, monthAgo, today));
        read("customerReports.accounts", () -> customerReports.accounts(company, customer, units, monthAgo, today));
        read("customerReports.transactions", () -> customerReports.transactions(company, units, customer, monthAgo, today,
                null, List.of()));
        read("customerReports.transactions (item, types)", () -> customerReports.transactions(company, units, customer,
                monthAgo, today, "a_%", List.of(17, 19)));
        read("customerReports.openCreditMemoRequests", () -> customerReports.openCreditMemoRequests(customer, units));
        read("customerReports.orderStatus", () -> customerReports.orderStatus(company, units));
        read("customerReports.deliveryStatus", () -> customerReports.deliveryStatus(company, units));
        read("customerReports.openOrders (SP_BP_OPEN_DOCS)", () -> customerReports.openOrders(customer, u));
        read("customerReports.deliveries (SP_BP_DELIVERS)", () -> customerReports.deliveries(customer, u));
        read("customerReports.exchangeItems", () -> customerReports.exchangeItems(units));
        read("customerReports.returnableSales (SP_TRX_FOR_RETURN)", () -> customerReports.returnableSales(customer, item, BigDecimal.ONE));
        read("customerReports.locations", () -> customerReports.locations(units));
        read("customerReports.location", () -> customerReports.location(customer));
        for (DocumentKind kind : DocumentKind.values()) {
            read("customerReports.documentHeader(" + kind + ")", () -> customerReports.documentHeader(kind, NONE));
            read("customerReports.documentLines(" + kind + ")", () -> customerReports.documentLines(kind, NONE));
        }

        // Milestone 10 reads.
        read("accounts.accountExists", () -> new CustomerAccountRepository(jdbc, new JdbcTemplate(dataSource))
                .accountExists(customer, unit));
        read("saleOrders.findForCancel (FN_GET_DOC_PICK_STATUS)", () -> saleOrders.findForCancel(order));
        read("eInvoices.findInvoice", () -> new EInvoiceRequestRepository(jdbc).findInvoice(NONE));

        read("stagingLock.lockResource (sp_getapplock)", () -> {
            stagingLock.lockResource("zdroid:dbcheck");
            return "lock taken";
        });
        // As IdempotentWriter does it: the lock is the first statement of a new transaction. Under the
        // driver's implicit transactions this failed (-999) until the lock opened the transaction itself.
        read("stagingLock first in a new transaction", () -> {
            TransactionTemplate fresh = new TransactionTemplate(txManager);
            fresh.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return fresh.execute(status -> {
                status.setRollbackOnly();
                stagingLock.lock("zdroid-dbcheck");
                return "lock taken";
            });
        });
        read("idempotency.find (ZDROID schema)", () -> idempotency.find(u, "dbcheck-key"));
    }

    private void read(String name, Callable<?> call) {
        try {
            Object r = call.call();
            String detail = switch (r) {
                case Collection<?> c -> c.size() + " row(s)";
                case Map<?, ?> m -> m.size() + " entr(y/ies)";
                case Optional<?> o -> o.isPresent() ? "found" : "not found";
                case null -> "null";
                default -> String.valueOf(r);
            };
            line("  OK    " + name + ": " + detail);
        } catch (Exception e) {
            failures++;
            line("  FAIL  " + name + ": " + rootMessage(e));
        }
    }

    private void expect(String name, Callable<Boolean> check) {
        try {
            if (Boolean.TRUE.equals(check.call())) {
                line("  OK    " + name);
            } else {
                failures++;
                line("  FAIL  " + name);
            }
        } catch (Exception e) {
            failures++;
            line("  FAIL  " + name + ": " + rootMessage(e));
        }
    }
    // --- writes (compiled only) ----------------------------------------------------------------

    private void writes() {
        line("");
        line("== Write statements (compiled only, nothing executed) ==");
        CompileOnlyDataSource ds = new CompileOnlyDataSource(dataSource);
        JdbcClient c = JdbcClient.create(ds);
        JdbcTemplate t = new JdbcTemplate(ds);

        // The method must be able to tell a good statement from a bad one.
        write(ds, "control: unknown column (must FAIL)", true,
                () -> c.sql("UPDATE BMS_FORM_LOCKS SET NO_SUCH_COLUMN = :v WHERE 1 = 0").param("v", 1).update());
        write(ds, "control: unknown table (must FAIL)", true,
                () -> c.sql("DELETE FROM NO_SUCH_TABLE_DBCHECK WHERE X = :v").param("v", 1).update());

        LocalDate today = LocalDate.now();
        String u = "DBCHECK";
        String dev = "dbcheck-device";
        BigDecimal one = BigDecimal.ONE;

        write(ds, "users.recordLogon", false, () -> new BmsUserRepository(c, t).recordLogon(u, dev, "android", "1.0", "ZDroid"));
        write(ds, "idempotency.save", false, () -> new IdempotencyStore(c).save(u, "dbcheck-key", "op", "hash", 200, "{}"));
        DocumentLockRepository lockRepo = new DocumentLockRepository(c);
        write(ds, "locks.insert", false, () -> lockRepo.insert(NONE, "1", u));
        write(ds, "locks.deleteOwn", false, () -> lockRepo.deleteOwn(NONE, u));

        StockCountRepository countRepo = new StockCountRepository(c, t);
        write(ds, "counts.changePickStatus", false, () -> countRepo.changePickStatus(u, NONE, "N", "I"));
        CountHeader header = new CountHeader(NONE, today, "", "01", "1000", "01", false, CountStatus.IN_PROGRESS);
        write(ds, "counts.replaceResult", false, () -> countRepo.replaceResult(u, header,
                List.of(new CountedItem("X", one))));

        SalesDocumentRepository sales = new SalesDocumentRepository(c, t);
        SalesDocumentRequest doc = new SalesDocumentRequest(SalesDocumentType.SALE, "DBCHECK1", LocalDateTime.now(), "C",
                "S", "01", "note", PayMethod.CSH, "V18",
                List.of(new Line("X", one, one, BigDecimal.ZERO, 1, "PREV")));
        write(ds, "sales.stage", false, () -> sales.stage(u, "1000", "01", dev, doc, SalesDocumentType.SALE, Map.of("X", one)));
        for (SalesDocumentType type : SalesDocumentType.values()) {
            write(ds, "sales.createDocument(" + type + ")", false, () -> sales.createDocument(u, type));
        }

        PaymentRepository pay = new PaymentRepository(c, t);
        PaymentRequest invoicePay = new PaymentRequest(PaymentKind.INVOICE, "C", "S", today, "AZN", one, "STD", null,
                List.of(new InvoiceAllocation(1L, "INV1", today, 2, one, "AZN", one, "STD", one)));
        PaymentRequest deposit = new PaymentRequest(PaymentKind.DEPOSIT, "C", "S", today, "AZN", one, "STD", one, List.of());
        write(ds, "payments.stageInvoicePayment", false, () -> pay.stageInvoicePayment(u, dev, invoicePay));
        write(ds, "payments.stageDeposit", false, () -> pay.stageDeposit(u, dev, deposit));
        for (PaymentKind kind : PaymentKind.values()) {
            write(ds, "payments.createCashDocuments(" + kind + ")", false, () -> pay.createCashDocuments(u, kind));
        }

        WarehouseTransferRepository wt = new WarehouseTransferRepository(c, t);
        write(ds, "warehouseTransfers.stage", false, () -> wt.stage(u, dev, new WarehouseTransferRequest("01", "02",
                List.of(new az.inci.zdroid.api.transfers.WarehouseTransferDtos.Line("X", one)))));
        write(ds, "warehouseTransfers.createDocument", false, () -> wt.createDocument(u));

        SaleOrderRepository so = new SaleOrderRepository(c, t);
        write(ds, "saleOrders.updateLine", false, () -> so.updateLine(NONE, "X", one, BigDecimal.ZERO, 1, u, dev));
        write(ds, "saleOrders.deleteLine", false, () -> so.deleteLine(NONE, 1, u, dev));
        write(ds, "saleOrders.approve", false, () -> so.approve(NONE, u, dev));
        write(ds, "saleOrders.cancel", false, () -> so.cancel("1000", NONE, u, dev));

        SaleRequestRepository sr = new SaleRequestRepository(c, t);
        write(ds, "saleRequests.updateLine", false, () -> sr.updateLine(NONE, "X", one, BigDecimal.ZERO, 1, u, dev));
        write(ds, "saleRequests.deleteLine", false, () -> sr.deleteLine(NONE, 1, u, dev));
        write(ds, "saleRequests.cancel", false, () -> sr.cancel(NONE, u, dev));
        write(ds, "saleRequests.convertToOrder", false, () -> sr.convertToOrder(NONE, u, dev));

        TransferDocumentRepository td = new TransferDocumentRepository(c, t);
        write(ds, "transfers.updatePicked", false, () -> td.updatePicked(NONE, "X", one, 1, u, dev));
        for (CopyStep step : CopyStep.values()) {
            write(ds, "transfers.copyToNextStage(" + step + ")", false, () -> td.copyToNextStage(step, NONE, u, dev));
        }
        write(ds, "transfers.updateOrderLine", false, () -> td.updateOrderLine(NONE, "X", one, 1, u, dev));
        write(ds, "transfers.deleteOrderLine", false, () -> td.deleteOrderLine(NONE, 1, u, dev));
        write(ds, "transfers.approveOrder", false, () -> td.approveOrder(NONE, u, dev));
        write(ds, "transfers.cancelOrder", false, () -> td.cancelOrder("1000", NONE, u, dev));

        write(ds, "priceChecks.check (SP_CHECK_PRICE)", false,
                () -> new PriceCheckRepository(c).check("0000", "P01", one, u, dev));

        CustomerAccountRepository acc = new CustomerAccountRepository(c, t);
        write(ds, "accounts.saveLocation (+ SP_RESTORE_CREDIT_LIMIT)", false,
                () -> acc.saveLocation(NONE, new BigDecimal("40.4"), new BigDecimal("49.8"), u));
        write(ds, "accounts.updateCreditLimit", false, () -> acc.updateCreditLimit(NONE, NONE, one, u, dev));
        write(ds, "accounts.updateSaleTarget", false, () -> acc.updateSaleTarget(NONE, NONE, one));
        write(ds, "accounts.updatePaymentTarget", false, () -> acc.updatePaymentTarget(NONE, NONE, one));
        write(ds, "eInvoices.copy (SP_SIN_TO_VHF)", false, () -> new EInvoiceRequestRepository(c).copy(NONE, u, dev));
        LabelPrintRepository lbl = new LabelPrintRepository(c);
        write(ds, "labels.clear", false, () -> lbl.clear(u));
        write(ds, "labels.add (SP_INSERT_BARCODE_PRINT_DATA)", false, () -> lbl.add(u, "0000", 1));
    }

    private void write(CompileOnlyDataSource ds, String name, boolean mustFail, Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            // Expected now and then: the compile-only source answers every query with no rows.
        }
        List<CompileOnlyDataSource.Finding> found = ds.drain();
        if (found.isEmpty()) {
            failures++;
            line("  FAIL  " + name + ": no statement reached the database");
            return;
        }
        for (CompileOnlyDataSource.Finding f : found) {
            boolean ok = f.ok() != mustFail;
            if (!ok) {
                failures++;
            }
            String verdict = mustFail ? (f.ok() ? "FAIL  (check method did not detect the error!)" : "OK    (detected)") : (ok ? "OK  " : "FAIL");
            line("  " + verdict + "  " + name + ": " + abbreviate(f.firstLine()));
            if (f.error() != null) {
                line("          error: " + f.error());
            }
            f.procedures().forEach(p -> line("          " + p));
        }
    }

    // --- helpers ------------------------------------------------------------------------------

    private String sample(String sql) {
        try {
            return jdbc.sql(sql).query(String.class).optional().orElse(null);
        } catch (Exception e) {
            line("  (sample query failed: " + rootMessage(e) + ")");
            return null;
        }
    }

    private static String orNone(String value) {
        return value == null ? NONE : value;
    }

    private static String abbreviate(String s) {
        return s.length() > 90 ? s.substring(0, 90) + "..." : s;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    private void line(String s) {
        report.add(s);
    }
}
