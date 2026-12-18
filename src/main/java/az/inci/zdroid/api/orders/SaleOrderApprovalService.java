package az.inci.zdroid.api.orders;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentLine;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LineChange;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentLockService;
import az.inci.zdroid.api.orders.SaleOrderRepository.OrderHeader;
import az.inci.zdroid.api.user.UserScopeService;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Approval of sale orders that went over the allowed discount (legacy "Təsdiqləmələr" screen).
 * Only order approvers (zdroid.permissions.order-approvers) may use it; legacy hid the menu from
 * everyone else but the service itself let anybody approve. Every change needs the order's lock
 * and an order that is still awaiting approval.
 */
@Service
public class SaleOrderApprovalService {

    private static final Logger log = LoggerFactory.getLogger(SaleOrderApprovalService.class);

    private final SaleOrderRepository repo;
    private final DocumentLockService locks;
    private final ZdroidProperties props;
    private final UserScopeService scopes;

    public SaleOrderApprovalService(SaleOrderRepository repo, DocumentLockService locks, ZdroidProperties props,
                                    UserScopeService scopes) {
        this.repo = repo;
        this.locks = locks;
        this.props = props;
        this.scopes = scopes;
    }

    public List<OrderHeader> awaitingApproval(CurrentUser user) {
        requireApprover(user);
        return repo.findAwaitingApproval();
    }

    public SaleOrderDetail get(CurrentUser user, String trxNo) {
        requireApprover(user);
        OrderHeader h = header(trxNo);
        return new SaleOrderDetail(h, repo.findLines(h.trxNo()));
    }

    public LockStatus lockStatus(CurrentUser user, String trxNo) {
        requireApprover(user);
        return locks.status(user, header(trxNo).trxNo());
    }

    public LockStatus lock(CurrentUser user, String trxNo) {
        requireApprover(user);
        return locks.acquire(user, header(trxNo).trxNo(), repo.formId());
    }

    public LockStatus unlock(CurrentUser user, String trxNo) {
        requireApprover(user);
        return locks.release(user, trxNo);
    }

    @Transactional
    public List<DocumentLine> changeLine(CurrentUser user, String trxNo, long lineId, LineChange change) {
        OrderHeader h = writable(user, trxNo);
        String itemCode = repo.findLineItem(h.trxNo(), lineId).orElseThrow(SaleOrderApprovalService::lineNotFound);
        erp(() -> repo.updateLine(h.trxNo(), itemCode, change.quantity(), change.discount(), lineId,
                user.userId(), user.deviceId()));
        log.info("User {} changed line {} of order {}: qty {}, discount {}", user.userId(), lineId, h.trxNo(),
                change.quantity(), change.discount());
        return repo.findLines(h.trxNo());
    }

    @Transactional
    public List<DocumentLine> deleteLine(CurrentUser user, String trxNo, long lineId) {
        OrderHeader h = writable(user, trxNo);
        repo.findLineItem(h.trxNo(), lineId).orElseThrow(SaleOrderApprovalService::lineNotFound);
        if (repo.countLines(h.trxNo()) <= 1) {
            // Legacy left the totals of an empty order unchanged; cancel the order instead.
            throw ApiException.conflict("last_line", "This is the order's last line; cancel the order instead.", Map.of());
        }
        repo.deleteLine(h.trxNo(), lineId, user.userId(), user.deviceId());
        log.info("User {} deleted line {} of order {}", user.userId(), lineId, h.trxNo());
        return repo.findLines(h.trxNo());
    }

    @Transactional
    public DocumentResult approve(CurrentUser user, String trxNo) {
        OrderHeader h = writable(user, trxNo);
        if (repo.approve(h.trxNo(), user.userId(), user.deviceId()) == 0) {
            throw notAwaiting();
        }
        log.info("User {} approved order {}", user.userId(), h.trxNo());
        return new DocumentResult(h.trxNo(), "APPROVED");
    }

    @Transactional
    public DocumentResult cancel(CurrentUser user, String trxNo) {
        OrderHeader h = writable(user, trxNo);
        String company = scopes.scopeOf(user).company().trim();
        if (company.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_company_configured",
                    "No company is set for this user in the ERP (PARAM_COMPANY).");
        }
        erp(() -> repo.cancel(company, h.trxNo(), user.userId(), user.deviceId()));
        log.info("User {} cancelled order {}", user.userId(), h.trxNo());
        return new DocumentResult(h.trxNo(), "CANCELLED");
    }

    private OrderHeader writable(CurrentUser user, String trxNo) {
        requireApprover(user);
        OrderHeader h = header(trxNo);
        locks.requireHeldBy(user, h.trxNo());
        if (h.recStatus() != SaleOrderRepository.AWAITING_APPROVAL) {
            throw notAwaiting();
        }
        return h;
    }

    private void requireApprover(CurrentUser user) {
        if (!props.permissions().isOrderApprover(user.userId())) {
            throw ApiException.forbidden("not_order_approver", "You may not approve sale orders.");
        }
    }

    private OrderHeader header(String trxNo) {
        return repo.findHeader(trxNo).orElseThrow(() ->
                ApiException.notFound("order_not_found", "No such sale order."));
    }

    /** Business errors raised by ERP procedures are meant for the user, as for uploads. */
    private static void erp(Runnable call) {
        try {
            call.run();
        } catch (DataAccessException e) {
            String message = az.inci.zdroid.api.common.Sql.businessErrorMessage(e).orElseThrow(() -> e);
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "erp_rejected", message);
        }
    }

    private static ApiException lineNotFound() {
        return ApiException.notFound("line_not_found", "The order has no such line.");
    }

    private static ApiException notAwaiting() {
        return ApiException.conflict("not_awaiting_approval", "The order is no longer awaiting approval.", Map.of());
    }

    public record SaleOrderDetail(OrderHeader order, List<DocumentLine> lines) {
    }
}
