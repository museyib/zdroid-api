package az.inci.zdroid.api.invoices;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.invoices.EInvoiceRequestRepository.CopyResult;
import az.inci.zdroid.api.invoices.EInvoiceRequestRepository.Invoice;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Asks accounting for an e-invoice (VHF) for a sales invoice paid by bank and not yet taxed (the
 * "copy to e-invoice" button of the customer transactions report). Legacy let anybody copy any
 * invoice, any number of times, and reported nothing when the procedure did nothing.
 * Deliberately not @Transactional: see {@link EInvoiceRequestRepository}.
 */
@Service
public class EInvoiceRequestService {

    private static final Logger log = LoggerFactory.getLogger(EInvoiceRequestService.class);

    private final EInvoiceRequestRepository repo;
    private final ScopeRepository checks;
    private final UserScopeService scopes;

    public EInvoiceRequestService(EInvoiceRequestRepository repo, ScopeRepository checks, UserScopeService scopes) {
        this.repo = repo;
        this.checks = checks;
        this.scopes = scopes;
    }

    public EInvoiceRequest request(CurrentUser user, String trxNo) {
        UserScope s = scopes.scopeOf(user);
        Invoice inv = repo.findInvoice(trxNo.trim()).orElseThrow(EInvoiceRequestService::notFound);
        if (!s.hasSalesUnits() || inv.customerCode() == null
                || !checks.customerInScope(s.salesUnitList(), inv.customerCode())) {
            throw notFound();
        }
        if (!"BANK".equalsIgnoreCase(String.valueOf(inv.payMethod()).trim()) || inv.taxed() || inv.lineCount() == 0) {
            throw ApiException.conflict("not_eligible",
                    "Only untaxed sales invoices paid by bank can get an e-invoice.",
                    Map.of("payMethod", String.valueOf(inv.payMethod()), "taxed", inv.taxed()));
        }
        CopyResult r = repo.copy(inv.trxNo(), user.userId(), user.deviceId());
        if (!r.lockTaken()) {
            throw ApiException.conflict("copy_in_progress", "This invoice is being copied right now; try again.", Map.of());
        }
        if (r.error() != null) {
            log.error("SP_SIN_TO_VHF failed for {} (user {}): {}", inv.trxNo(), user.userId(), r.error());
            throw new IllegalStateException("e-invoice copy failed");
        }
        if (r.requestNo() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "erp_rejected",
                    "The ERP did not create an e-invoice request for this invoice.");
        }
        if (r.created()) {
            log.info("User {} requested e-invoice {} for invoice {}", user.userId(), r.requestNo(), inv.trxNo());
        }
        return new EInvoiceRequest(inv.trxNo(), r.requestNo(), r.created());
    }

    private static ApiException notFound() {
        return ApiException.notFound("invoice_not_found", "No such invoice.");
    }

    /** @param created false when an open request already existed; it is returned instead */
    public record EInvoiceRequest(String invoiceNo, String requestNo, boolean created) {
    }
}
