package az.inci.zdroid.api.reports;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.reports.CustomerReportRepository.CreditMemoRequest;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerAccount;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerBalance;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerDocument;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerLocation;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerTransaction;
import az.inci.zdroid.api.reports.CustomerReportRepository.DeliveryStatusRow;
import az.inci.zdroid.api.reports.CustomerReportRepository.DocumentHeader;
import az.inci.zdroid.api.reports.CustomerReportRepository.DocumentKind;
import az.inci.zdroid.api.reports.CustomerReportRepository.DocumentLine;
import az.inci.zdroid.api.reports.CustomerReportRepository.ExchangeItem;
import az.inci.zdroid.api.reports.CustomerReportRepository.OrderStatusRow;
import az.inci.zdroid.api.reports.CustomerReportRepository.ReturnableSale;
import az.inci.zdroid.api.user.UserScope;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * Customer, order-status and document reports. Legacy ran these for any customer, sales unit or
 * document number the app sent; here they are limited to the user's sales units (see
 * {@link ReportScopes}). SP_BP_OPEN_DOCS and SP_BP_DELIVERS limit their rows by user id themselves,
 * but treat an empty PARAM_MANAGER as every sales unit, so their rows are filtered again here.
 */
@Service
public class CustomerReportService {

    private static final int MAX_TYPES = 20;

    private final CustomerReportRepository repo;
    private final ReportScopes scopes;
    private final ZdroidProperties props;

    CustomerReportService(CustomerReportRepository repo, ReportScopes scopes, ZdroidProperties props) {
        this.repo = repo;
        this.scopes = scopes;
        this.props = props;
    }

    public List<CustomerBalance> balances(CurrentUser user, String salesUnit, LocalDate from, LocalDate to) {
        ReportScopes.checkPeriod(from, to);
        UserScope s = scopes.withUnits(user);
        return repo.balances(scopes.unitOrAll(s, salesUnit), from, to);
    }

    public AccountReport account(CurrentUser user, String customer, String salesUnit, LocalDate from, LocalDate to) {
        ReportScopes.checkPeriod(from, to);
        UserScope s = scopes.withUnits(user);
        scopes.requireCustomer(s, customer);
        List<CustomerAccount> accounts = repo.accounts(ReportScopes.company(s), customer,
                scopes.unitOrAll(s, salesUnit), from, to);
        if (accounts.isEmpty()) {
            throw ApiException.notFound("customer_not_found", "No account of this customer with your sales units.");
        }
        return new AccountReport(accounts, props.permissions().isCreditLimitEditor(user.userId()));
    }

    public List<CustomerTransaction> transactions(CurrentUser user, String customer, LocalDate from, LocalDate to,
                                                  String item, List<Integer> types) {
        ReportScopes.checkPeriod(from, to);
        List<Integer> typeList = types == null ? List.of() : types.stream().distinct().toList();
        if (typeList.size() > MAX_TYPES) {
            throw ApiException.badRequest("too_many_types", "At most " + MAX_TYPES + " transaction types.");
        }
        UserScope s = scopes.withUnits(user);
        String itemFilter = item == null || item.isBlank() ? null : item.trim();
        if (customer == null) {
            // Legacy: without a customer, an item, a keyword or a type must narrow it ("Müştəri və ya mal seçilməyib!").
            if (itemFilter == null && typeList.isEmpty()) {
                throw ApiException.badRequest("filter_required", "Without a customer, give an item or a transaction type.");
            }
        } else {
            scopes.requireCustomer(s, customer);
        }
        return repo.transactions(ReportScopes.company(s), String.join(",", s.salesUnits()), customer, from, to,
                itemFilter, typeList);
    }

    public List<CreditMemoRequest> openCreditMemoRequests(CurrentUser user, String customer, String salesUnit) {
        UserScope s = scopes.withUnits(user);
        scopes.requireCustomer(s, customer);
        return repo.openCreditMemoRequests(customer, scopes.unitOrAll(s, salesUnit));
    }

    public List<OrderStatusRow> orderStatus(CurrentUser user, String salesUnit) {
        UserScope s = scopes.withUnits(user);
        return repo.orderStatus(ReportScopes.company(s), scopes.unitOrAll(s, salesUnit));
    }

    public List<DeliveryStatusRow> deliveryStatus(CurrentUser user, String salesUnit) {
        UserScope s = scopes.withUnits(user);
        return repo.deliveryStatus(ReportScopes.company(s), scopes.unitOrAll(s, salesUnit));
    }

    public List<CustomerDocument> openOrders(CurrentUser user, String customer) {
        return scopes.visibleRows(scopes.of(user), repo.openOrders(customer, user.userId()),
                CustomerDocument::salesUnitCode, CustomerDocument::warehouseCode);
    }

    public List<CustomerDocument> deliveries(CurrentUser user, String customer) {
        return scopes.visibleRows(scopes.of(user), repo.deliveries(customer, user.userId()),
                CustomerDocument::salesUnitCode, CustomerDocument::warehouseCode);
    }

    /** Legacy showed this report only to a fixed list of users (menu 514): the order approvers. */
    public List<ExchangeItem> exchangeItems(CurrentUser user) {
        if (!props.permissions().isOrderApprover(user.userId())) {
            throw ApiException.forbidden("not_allowed", "This report is for order approvers.");
        }
        return repo.exchangeItems(String.join(",", scopes.withUnits(user).salesUnits()));
    }

    public List<ReturnableSale> returnableSales(CurrentUser user, String customer, String itemCode,
                                                BigDecimal quantity) {
        if (quantity.signum() <= 0) {
            throw ApiException.badRequest("invalid_quantity", "Quantity must be positive.");
        }
        UserScope s = scopes.withUnits(user);
        scopes.requireCustomer(s, customer);
        return repo.returnableSales(customer, itemCode.trim(), quantity);
    }

    public List<CustomerLocation> locations(CurrentUser user) {
        return repo.locations(String.join(",", scopes.withUnits(user).salesUnits()));
    }

    public CustomerLocation location(CurrentUser user, String customer) {
        UserScope s = scopes.withUnits(user);
        scopes.requireCustomer(s, customer);
        return repo.location(customer).orElse(new CustomerLocation(customer, null, null));
    }

    /**
     * One document with its lines: replaces legacy {@code getdoc} (HTML), {@code getDocForPrint}
     * (A4 HTML), {@code getDoc} (receipt printer) and {@code getOrderForStatsByNo}; the app lays it
     * out. Visible when its sales unit is in the user's hierarchy or its warehouse is one of the
     * user's; otherwise 404, so numbers cannot be probed.
     */
    public DocumentReport document(CurrentUser user, String trxNo) {
        String no = trxNo.trim();
        DocumentKind kind = DocumentKind.of(no).orElseThrow(() -> ApiException.notFound("document_not_found",
                "No such document."));
        DocumentHeader header = repo.documentHeader(kind, no).orElseThrow(() -> ApiException.notFound(
                "document_not_found", "No such document."));
        UserScope s = scopes.of(user);
        boolean visible = (s.hasSalesUnits() && scopes.unitInScope(s, header.salesUnitCode()))
                || (header.warehouseCode() != null
                && s.warehouses().contains(header.warehouseCode().trim().toUpperCase(Locale.ROOT)));
        if (!visible) {
            throw ApiException.notFound("document_not_found", "No such document.");
        }
        List<DocumentLine> lines = repo.documentLines(kind, no);
        BigDecimal net = lines.stream().map(DocumentLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal discount = lines.stream().map(DocumentLine::discountAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal tax = lines.stream().map(DocumentLine::tax).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new DocumentReport(kind, header, lines,
                new DocumentTotals(net.add(discount), discount, net, tax, net.add(tax)));
    }

    /** @param canEditCreditLimit the user may change credit limits (legacy isChangeable) */
    public record AccountReport(List<CustomerAccount> accounts, boolean canEditCreditLimit) {
    }

    /** Same figures as the legacy document footer: gross, discount, net, tax, total. */
    public record DocumentTotals(BigDecimal gross, BigDecimal discount, BigDecimal net, BigDecimal tax,
                                 BigDecimal total) {
    }

    public record DocumentReport(DocumentKind kind, DocumentHeader header, List<DocumentLine> lines,
                                 DocumentTotals totals) {
    }
}
