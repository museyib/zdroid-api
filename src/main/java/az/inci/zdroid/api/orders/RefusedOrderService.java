package az.inci.zdroid.api.orders;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.ErpCalls;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentLockService;
import az.inci.zdroid.api.orders.SaleOrderRepository.OrderForCancel;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Legacy {@code cancelSaleOrder}: the cancel button of the order-status screen, offered for an order
 * whose lines were refused or cancelled in picking. Legacy let anybody cancel any order number and
 * checked the pick status only in the app. Here, server-side:
 * <ul>
 *   <li>the order must be one the user sees in that screen (same rule as SP_BP_OPEN_DOCS: its sales
 *       unit in the user's hierarchy, or its warehouse the user's PARAM_WHS), else 404;</li>
 *   <li>its pick status must be 'C' and it must still be open (record status 0-3), else 409;</li>
 *   <li>the user must hold its lock, which the screen takes on opening, as in legacy.</li>
 * </ul>
 */
@Service
public class RefusedOrderService {

    private static final Logger log = LoggerFactory.getLogger(RefusedOrderService.class);
    static final String REFUSED = "C";

    private final SaleOrderRepository repo;
    private final DocumentLockService locks;
    private final ScopeRepository checks;
    private final UserScopeService scopes;

    public RefusedOrderService(SaleOrderRepository repo, DocumentLockService locks, ScopeRepository checks,
                               UserScopeService scopes) {
        this.repo = repo;
        this.locks = locks;
        this.checks = checks;
        this.scopes = scopes;
    }

    public LockStatus lockStatus(CurrentUser user, String trxNo) {
        return locks.status(user, visible(user, scopes.scopeOf(user), trxNo).trxNo());
    }

    public LockStatus lock(CurrentUser user, String trxNo) {
        return locks.acquire(user, visible(user, scopes.scopeOf(user), trxNo).trxNo(), repo.formId());
    }

    public LockStatus unlock(CurrentUser user, String trxNo) {
        return locks.release(user, trxNo);
    }

    @Transactional
    public DocumentResult cancel(CurrentUser user, String trxNo) {
        UserScope s = scopes.scopeOf(user);
        OrderForCancel o = visible(user, s, trxNo);
        locks.requireHeldBy(user, o.trxNo());
        if (o.recStatus() < 0 || o.recStatus() > 3) {
            throw ApiException.conflict("order_closed", "The order is already closed.", Map.of("status", o.recStatus()));
        }
        if (!REFUSED.equals(o.pickStatus() == null ? null : o.pickStatus().trim())) {
            throw ApiException.conflict("order_not_refused",
                    "Only orders refused or cancelled in picking can be cancelled here.",
                    Map.of("pickStatus", String.valueOf(o.pickStatus())));
        }
        String company = s.company().trim();
        if (company.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_company_configured",
                    "No company is set for this user in the ERP (PARAM_COMPANY).");
        }
        ErpCalls.run(() -> repo.cancel(company, o.trxNo(), user.userId(), user.deviceId()));
        log.info("User {} cancelled refused order {}", user.userId(), o.trxNo());
        return new DocumentResult(o.trxNo(), "CANCELLED");
    }

    private OrderForCancel visible(CurrentUser user, UserScope s, String trxNo) {
        OrderForCancel o = repo.findForCancel(trxNo.trim()).orElseThrow(RefusedOrderService::notFound);
        boolean byUnit = s.hasSalesUnits() && o.salesUnitCode() != null
                && checks.salesUnitInScope(s.salesUnitList(), o.salesUnitCode());
        boolean byWarehouse = !s.warehouse().isBlank() && o.warehouseCode() != null
                && s.warehouse().trim().equalsIgnoreCase(o.warehouseCode().trim());
        if (!byUnit && !byWarehouse) {
            log.debug("User {} asked for order {} outside their scope", user.userId(), trxNo);
            throw notFound();
        }
        return o;
    }

    private static ApiException notFound() {
        return ApiException.notFound("order_not_found", "No such sale order.");
    }
}
