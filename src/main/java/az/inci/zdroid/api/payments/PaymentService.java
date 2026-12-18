package az.inci.zdroid.api.payments;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.IdempotentWriter;
import az.inci.zdroid.api.common.IdempotentWriter.Outcome;
import az.inci.zdroid.api.payments.PaymentDtos.InvoiceAllocation;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentKind;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentRequest;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentResult;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import java.math.BigDecimal;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Cash collected by a sales rep, uploaded from the device. Replaces the legacy
 * {@code sendInvoicePayments} and {@code sendDepositPayments}, with the same staging tables and
 * ERP procedures, inside {@link IdempotentWriter} (transaction, per-user lock, safe retries).
 *
 * <p>Money that was physically collected must always be recordable, so an invoice allocation is
 * not rejected because the invoice is no longer open on the server: the device's copy of the
 * invoice is stored, as the legacy app did, and the ERP procedure decides.
 */
@Service
public class PaymentService {

    static final String OPERATION = "payment";

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final IdempotentWriter writer;
    private final PaymentRepository repo;
    private final ScopeRepository scopeChecks;
    private final UserScopeService scopes;

    public PaymentService(IdempotentWriter writer, PaymentRepository repo, ScopeRepository scopeChecks,
                          UserScopeService scopes) {
        this.writer = writer;
        this.repo = repo;
        this.scopeChecks = scopeChecks;
        this.scopes = scopes;
    }

    public Outcome<PaymentResult> submit(CurrentUser user, String idempotencyKey, PaymentRequest payment) {
        BigDecimal total = checkShape(payment);
        return writer.execute(user, idempotencyKey, OPERATION, payment, PaymentResult.class, () -> {
            checkScope(scopes.scopeOf(user), payment);
            if (payment.kind() == PaymentKind.INVOICE) {
                repo.stageInvoicePayment(user.userId(), user.deviceId(), payment);
            } else {
                repo.stageDeposit(user.userId(), user.deviceId(), payment);
            }
            repo.createCashDocuments(user.userId(), payment.kind());
            log.info("Payment ({}, {} {}) from customer {} submitted by user {} from device {}",
                    payment.kind(), total, payment.currency(), payment.customerCode(), user.userId(), user.deviceId());
            return new PaymentResult(payment.kind(), payment.customerCode(), total, payment.currency(), "SUBMITTED");
        });
    }

    /** Kind-specific rules the annotations cannot express. Returns the payment total. */
    static BigDecimal checkShape(PaymentRequest p) {
        List<InvoiceAllocation> invoices = p.invoices() == null ? List.of() : p.invoices();
        if (p.kind() == PaymentKind.DEPOSIT) {
            if (p.amount() == null) {
                throw ApiException.badRequest("amount_required", "A deposit needs an amount.");
            }
            if (!invoices.isEmpty()) {
                throw ApiException.badRequest("invoices_not_allowed", "A deposit is not applied to invoices.");
            }
            return p.amount();
        }
        if (invoices.isEmpty()) {
            throw ApiException.badRequest("invoices_required", "An invoice payment needs at least one invoice.");
        }
        if (p.amount() != null) {
            throw ApiException.badRequest("amount_not_allowed",
                    "For an invoice payment give the amount per invoice, not in total.");
        }
        if (invoices.stream().map(InvoiceAllocation::trxId).distinct().count() != invoices.size()) {
            throw ApiException.badRequest("duplicate_invoice", "Each invoice may appear only once in a payment.");
        }
        return invoices.stream().map(InvoiceAllocation::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void checkScope(UserScope scope, PaymentRequest p) {
        if (!scope.hasSalesUnits()) {
            throw ApiException.forbidden("no_sales_units", "This user has no sales units in the ERP.");
        }
        if (!scopeChecks.salesUnitInScope(scope.salesUnitList(), p.salesUnitCode())) {
            throw ApiException.forbidden("sales_unit_not_allowed", "This sales unit is not one of yours.");
        }
        if (!scopeChecks.customerInScope(scope.salesUnitList(), p.customerCode())) {
            throw ApiException.forbidden("customer_not_allowed", "This customer is not assigned to your sales units.");
        }
    }
}
