package az.inci.zdroid.api.requests;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.Sql;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentLine;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LineChange;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentDtos.NewLine;
import az.inci.zdroid.api.documents.DocumentLockService;
import az.inci.zdroid.api.requests.SaleRequestRepository.RequestHeader;
import az.inci.zdroid.api.requests.SaleRequestRepository.RequestSummary;
import az.inci.zdroid.api.sales.PricingRepository;
import az.inci.zdroid.api.sales.PricingRepository.ItemPrice;
import az.inci.zdroid.api.user.UserScope;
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
 * Open sale requests (legacy "Sorğu Statistikası" screen). Anyone who can see a request may
 * change or delete its lines; cancelling it or turning it into an order needs PARAM_BRANCH_MANAGER,
 * which legacy only checked in the app. Every change needs the request's lock and an open request.
 */
@Service
public class SaleRequestService {

    /** Legacy sent this fixed form id for request locks, whatever REQ_DOC.FORM_ID said. */
    static final String FORM_ID = "3030";
    static final int OPEN = 3;

    private static final Logger log = LoggerFactory.getLogger(SaleRequestService.class);

    private final SaleRequestRepository repo;
    private final DocumentLockService locks;
    private final UserScopeService scopes;
    private final PricingRepository pricing;

    public SaleRequestService(SaleRequestRepository repo, DocumentLockService locks, UserScopeService scopes,
                              PricingRepository pricing) {
        this.repo = repo;
        this.locks = locks;
        this.scopes = scopes;
        this.pricing = pricing;
    }

    public List<RequestSummary> open(CurrentUser user) {
        UserScope s = scopes.scopeOf(user);
        return repo.findOpen(s.warehouse().trim(), s.salesUnitList());
    }

    public SaleRequestDetail get(CurrentUser user, String trxNo) {
        RequestHeader h = visible(user, trxNo);
        return new SaleRequestDetail(h, repo.findOpenLines(h.trxNo()));
    }

    public LockStatus lockStatus(CurrentUser user, String trxNo) {
        return locks.status(user, visible(user, trxNo).trxNo());
    }

    public LockStatus lock(CurrentUser user, String trxNo) {
        return locks.acquire(user, visible(user, trxNo).trxNo(), FORM_ID);
    }

    public LockStatus unlock(CurrentUser user, String trxNo) {
        return locks.release(user, trxNo);
    }

    @Transactional
    public List<DocumentLine> changeLine(CurrentUser user, String trxNo, long lineId, LineChange change) {
        RequestHeader h = writable(user, trxNo, scopes.scopeOf(user));
        String itemCode = repo.findOpenLineItem(h.trxNo(), lineId).orElseThrow(SaleRequestService::lineNotFound);
        erp(() -> repo.updateLine(h.trxNo(), itemCode, change.quantity(), change.discount(), lineId,
                user.userId(), user.deviceId()));
        log.info("User {} changed line {} of request {}: qty {}, discount {}", user.userId(), lineId, h.trxNo(),
                change.quantity(), change.discount());
        return repo.findOpenLines(h.trxNo());
    }

    /**
     * Legacy "Mallar" on the request screen (which, through a reversed check in legacy, never sent
     * anything). The price is the request's price list's price, never the device's; the discount is
     * the caller's and, as for line changes, not checked against the maximum.
     */
    @Transactional
    public List<DocumentLine> addLine(CurrentUser user, String trxNo, NewLine line) {
        RequestHeader h = writable(user, trxNo, scopes.scopeOf(user));
        if (h.priceCode() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_price_code",
                    "Neither the request's lines nor its customer name a price list.");
        }
        ItemPrice price = pricing.findPrices(List.of(line.itemCode().trim()), h.priceCode()).values().stream()
                .findFirst()
                .orElseThrow(() -> ApiException.notFound("item_not_found", "No such item."));
        if (price.listPrice() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_price",
                    "The item has no price in the request's price list " + h.priceCode() + ".");
        }
        // The procedure would silently skip an item the request already has.
        if (repo.hasItem(h.trxNo(), price.itemCode())) {
            throw ApiException.conflict("item_on_request",
                    "The request already has this item; change its line instead.", Map.of());
        }
        erp(() -> repo.addLine(h.trxNo(), price.itemCode(), line.quantity(), price.listPrice(), line.discount(),
                h.priceCode(), user.userId(), user.deviceId()));
        log.info("User {} added {} x {} to request {} at {} ({}), discount {}", user.userId(), line.quantity(),
                price.itemCode(), h.trxNo(), price.listPrice(), h.priceCode(), line.discount());
        return repo.findOpenLines(h.trxNo());
    }

    @Transactional
    public List<DocumentLine> deleteLine(CurrentUser user, String trxNo, long lineId) {
        RequestHeader h = writable(user, trxNo, scopes.scopeOf(user));
        repo.findOpenLineItem(h.trxNo(), lineId).orElseThrow(SaleRequestService::lineNotFound);
        if (repo.countOpenLines(h.trxNo()) <= 1) {
            throw ApiException.conflict("last_line",
                    "This is the request's last open line; cancel the request instead.", Map.of());
        }
        repo.deleteLine(h.trxNo(), lineId, user.userId(), user.deviceId());
        log.info("User {} deleted line {} of request {}", user.userId(), lineId, h.trxNo());
        return repo.findOpenLines(h.trxNo());
    }

    @Transactional
    public DocumentResult cancel(CurrentUser user, String trxNo) {
        UserScope s = scopes.scopeOf(user);
        requireBranchManager(s);
        RequestHeader h = writable(user, trxNo, s);
        if (repo.cancel(h.trxNo(), user.userId(), user.deviceId()) == 0) {
            throw notOpen();
        }
        log.info("User {} cancelled request {}", user.userId(), h.trxNo());
        return new DocumentResult(h.trxNo(), "CANCELLED");
    }

    @Transactional
    public DocumentResult convertToOrder(CurrentUser user, String trxNo) {
        UserScope s = scopes.scopeOf(user);
        requireBranchManager(s);
        RequestHeader h = writable(user, trxNo, s);
        String error = erp(() -> repo.convertToOrder(h.trxNo(), user.userId(), user.deviceId()));
        if (error != null && !error.isBlank()) {
            // Throwing rolls back anything the procedure did before reporting the problem.
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "erp_rejected", error.trim());
        }
        log.info("User {} turned request {} into a sale order", user.userId(), h.trxNo());
        return new DocumentResult(h.trxNo(), "CONVERTED_TO_ORDER");
    }

    private RequestHeader writable(CurrentUser user, String trxNo, UserScope s) {
        RequestHeader h = visible(trxNo, s);
        locks.requireHeldBy(user, h.trxNo());
        if (h.recStatus() != OPEN) {
            throw notOpen();
        }
        return h;
    }

    private RequestHeader visible(CurrentUser user, String trxNo) {
        return visible(trxNo, scopes.scopeOf(user));
    }

    private RequestHeader visible(String trxNo, UserScope s) {
        return repo.findVisible(trxNo, s.warehouse().trim(), s.salesUnitList()).orElseThrow(() ->
                ApiException.notFound("request_not_found", "No such sale request in your warehouse or sales units."));
    }

    private static void requireBranchManager(UserScope s) {
        if (!s.branchManager()) {
            throw ApiException.forbidden("not_branch_manager",
                    "Only branch managers may cancel requests or turn them into orders.");
        }
    }

    private static void erp(Runnable call) {
        erp(() -> {
            call.run();
            return null;
        });
    }

    private static <T> T erp(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (DataAccessException e) {
            String message = Sql.businessErrorMessage(e).orElseThrow(() -> e);
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "erp_rejected", message);
        }
    }

    private static ApiException lineNotFound() {
        return ApiException.notFound("line_not_found", "The request has no such open line.");
    }

    private static ApiException notOpen() {
        return ApiException.conflict("request_not_open", "The request is no longer open.", Map.of());
    }

    public record SaleRequestDetail(RequestHeader request, List<DocumentLine> lines) {
    }
}
