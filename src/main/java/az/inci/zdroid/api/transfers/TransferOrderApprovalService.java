package az.inci.zdroid.api.transfers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.ErpCalls;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentDtos.QuantityChange;
import az.inci.zdroid.api.documents.DocumentLockService;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.TransferOrderHeader;
import az.inci.zdroid.api.transfers.TransferLineRepository.LineRef;
import az.inci.zdroid.api.transfers.TransferLineRepository.TransferLine;
import az.inci.zdroid.api.user.UserScopeService;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Approval of transfer orders (IRO, OINV_DOC type 41), the "transfer" tab of the legacy
 * "Təsdiqləmələr" screen. Same rules as sale order approval: order approvers only, the order's
 * lock, and an order still awaiting approval. Legacy checked none of these on the server.
 */
@Service
public class TransferOrderApprovalService {

    private static final Logger log = LoggerFactory.getLogger(TransferOrderApprovalService.class);

    private final TransferDocumentRepository docs;
    private final TransferLineRepository lines;
    private final DocumentLockService locks;
    private final ZdroidProperties props;
    private final UserScopeService scopes;

    public TransferOrderApprovalService(TransferDocumentRepository docs, TransferLineRepository lines,
                                        DocumentLockService locks, ZdroidProperties props, UserScopeService scopes) {
        this.docs = docs;
        this.lines = lines;
        this.locks = locks;
        this.props = props;
        this.scopes = scopes;
    }

    public List<TransferOrderHeader> awaitingApproval(CurrentUser user) {
        requireApprover(user);
        return docs.findOrdersAwaitingApproval();
    }

    public TransferOrderDetail get(CurrentUser user, String trxNo) {
        requireApprover(user);
        TransferOrderHeader h = header(trxNo);
        return new TransferOrderDetail(h, lines.findLines(TransferStage.ORDER, h.trxNo()));
    }

    public LockStatus lockStatus(CurrentUser user, String trxNo) {
        requireApprover(user);
        return locks.status(user, header(trxNo).trxNo());
    }

    public LockStatus lock(CurrentUser user, String trxNo) {
        requireApprover(user);
        return locks.acquire(user, header(trxNo).trxNo(), docs.formId(TransferStage.ORDER));
    }

    public LockStatus unlock(CurrentUser user, String trxNo) {
        requireApprover(user);
        return locks.release(user, trxNo);
    }

    @Transactional
    public List<TransferLine> changeLine(CurrentUser user, String trxNo, long lineId, QuantityChange change) {
        TransferOrderHeader h = writable(user, trxNo);
        LineRef line = lines.findLine(TransferStage.ORDER, h.trxNo(), lineId).orElseThrow(TransferOrderApprovalService::lineNotFound);
        ErpCalls.run(() -> docs.updateOrderLine(h.trxNo(), line.itemCode(), change.quantity(), lineId,
                user.userId(), user.deviceId()));
        log.info("User {} changed line {} of transfer order {}: qty {}", user.userId(), lineId, h.trxNo(), change.quantity());
        return lines.findLines(TransferStage.ORDER, h.trxNo());
    }

    @Transactional
    public List<TransferLine> deleteLine(CurrentUser user, String trxNo, long lineId) {
        TransferOrderHeader h = writable(user, trxNo);
        lines.findLine(TransferStage.ORDER, h.trxNo(), lineId).orElseThrow(TransferOrderApprovalService::lineNotFound);
        if (lines.countLines(TransferStage.ORDER, h.trxNo()) <= 1) {
            throw ApiException.conflict("last_line", "This is the order's last line; cancel the order instead.", Map.of());
        }
        docs.deleteOrderLine(h.trxNo(), lineId, user.userId(), user.deviceId());
        log.info("User {} deleted line {} of transfer order {}", user.userId(), lineId, h.trxNo());
        return lines.findLines(TransferStage.ORDER, h.trxNo());
    }

    @Transactional
    public DocumentResult approve(CurrentUser user, String trxNo) {
        TransferOrderHeader h = writable(user, trxNo);
        if (docs.approveOrder(h.trxNo(), user.userId(), user.deviceId()) == 0) {
            throw notAwaiting();
        }
        log.info("User {} approved transfer order {}", user.userId(), h.trxNo());
        return new DocumentResult(h.trxNo(), "APPROVED");
    }

    @Transactional
    public DocumentResult cancel(CurrentUser user, String trxNo) {
        TransferOrderHeader h = writable(user, trxNo);
        String company = scopes.scopeOf(user).company().trim();
        if (company.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_company_configured",
                    "No company is set for this user in the ERP (PARAM_COMPANY).");
        }
        ErpCalls.run(() -> docs.cancelOrder(company, h.trxNo(), user.userId(), user.deviceId()));
        log.info("User {} cancelled transfer order {}", user.userId(), h.trxNo());
        return new DocumentResult(h.trxNo(), "CANCELLED");
    }

    private TransferOrderHeader writable(CurrentUser user, String trxNo) {
        requireApprover(user);
        TransferOrderHeader h = header(trxNo);
        locks.requireHeldBy(user, h.trxNo());
        if (h.recStatus() != 2) {
            throw notAwaiting();
        }
        return h;
    }

    private void requireApprover(CurrentUser user) {
        if (!props.permissions().isOrderApprover(user.userId())) {
            throw ApiException.forbidden("not_order_approver", "You may not approve transfer orders.");
        }
    }

    private TransferOrderHeader header(String trxNo) {
        return docs.findOrder(trxNo).orElseThrow(() ->
                ApiException.notFound("transfer_order_not_found", "No such transfer order."));
    }

    private static ApiException lineNotFound() {
        return ApiException.notFound("line_not_found", "The transfer order has no such line.");
    }

    private static ApiException notAwaiting() {
        return ApiException.conflict("not_awaiting_approval", "The transfer order is no longer awaiting approval.", Map.of());
    }

    public record TransferOrderDetail(TransferOrderHeader order, List<TransferLine> lines) {
    }
}
