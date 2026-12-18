package az.inci.zdroid.api.transfers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.ErpCalls;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentDtos.PickedChange;
import az.inci.zdroid.api.documents.DocumentLockService;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.CopyStep;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.TransferHeader;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.TransferSummary;
import az.inci.zdroid.api.transfers.TransferLineRepository.LineRef;
import az.inci.zdroid.api.transfers.TransferLineRepository.TransferLine;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The transfer status screens (legacy "Transfer Statistikası"): the transfers of the user's own
 * warehouse, their lines, counting a shipment on arrival, and moving a transfer to its next stage.
 *
 * <p>Legacy trusted the company and warehouse the app sent, and any user could copy any document.
 * Here they come from the user's settings, and each step is allowed only from the side of the
 * transfer the legacy app offered it to:
 * <ul>
 *   <li>receive a shipment: the target warehouse;</li>
 *   <li>turn a request into an order: the source warehouse;</li>
 *   <li>ship an approved order: the source warehouse.</li>
 * </ul>
 * The three steps also need an own warehouse different from the order warehouse (legacy
 * {@code isHotSale}), the document's lock, and an open document.
 */
@Service
public class TransferDocumentService {

    private static final Logger log = LoggerFactory.getLogger(TransferDocumentService.class);

    private final TransferDocumentRepository docs;
    private final TransferLineRepository lines;
    private final DocumentLockService locks;
    private final UserScopeService scopes;

    public TransferDocumentService(TransferDocumentRepository docs, TransferLineRepository lines,
                                   DocumentLockService locks, UserScopeService scopes) {
        this.docs = docs;
        this.lines = lines;
        this.locks = locks;
        this.scopes = scopes;
    }

    public List<TransferSummary> list(CurrentUser user) {
        UserScope s = scopes.scopeOf(user);
        return docs.findForWarehouse(s.company().trim(), ownWarehouse(s));
    }

    public TransferDetail get(CurrentUser user, String trxNo) {
        TransferHeader h = header(trxNo, scopes.scopeOf(user));
        return new TransferDetail(h, lines.findLines(h.stage(), h.trxNo()));
    }

    public LockStatus lockStatus(CurrentUser user, String trxNo) {
        return locks.status(user, header(trxNo, scopes.scopeOf(user)).trxNo());
    }

    public LockStatus lock(CurrentUser user, String trxNo) {
        TransferHeader h = header(trxNo, scopes.scopeOf(user));
        return locks.acquire(user, h.trxNo(), docs.formId(h.stage()));
    }

    public LockStatus unlock(CurrentUser user, String trxNo) {
        return locks.release(user, trxNo);
    }

    /** Legacy {@code updateInvInTransferOut}: the receiving warehouse records what arrived. */
    @Transactional
    public List<TransferLine> setPicked(CurrentUser user, String trxNo, long lineId, PickedChange change) {
        UserScope s = scopes.scopeOf(user);
        TransferHeader h = header(trxNo, s);
        requireStage(h, TransferStage.SHIPMENT);
        requireTarget(h, s);
        locks.requireHeldBy(user, h.trxNo());
        requireOpen(h);
        LineRef line = lines.findLine(h.stage(), h.trxNo(), lineId).orElseThrow(() ->
                ApiException.notFound("line_not_found", "The shipment has no such line."));
        if (change.pickedQuantity().compareTo(line.openQuantity()) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "quantity_too_high",
                    "The counted quantity may not exceed the shipped quantity.", Map.of("maxQuantity", line.openQuantity()));
        }
        ErpCalls.run(() -> docs.updatePicked(h.trxNo(), line.itemCode(), change.pickedQuantity(), lineId,
                user.userId(), user.deviceId()));
        log.info("User {} counted {} on line {} of shipment {}", user.userId(), change.pickedQuantity(), lineId, h.trxNo());
        return lines.findLines(h.stage(), h.trxNo());
    }

    /** Legacy {@code copyToIti}. */
    @Transactional
    public DocumentResult receive(CurrentUser user, String trxNo) {
        return copy(user, trxNo, TransferStage.SHIPMENT, CopyStep.RECEIVE, "RECEIVED");
    }

    /** Legacy {@code copyToIro}. */
    @Transactional
    public DocumentResult convertToOrder(CurrentUser user, String trxNo) {
        return copy(user, trxNo, TransferStage.REQUEST, CopyStep.TO_ORDER, "CONVERTED_TO_ORDER");
    }

    /** Legacy {@code copyToIto}. */
    @Transactional
    public DocumentResult ship(CurrentUser user, String trxNo) {
        return copy(user, trxNo, TransferStage.ORDER, CopyStep.SHIP, "SHIPPED");
    }

    private DocumentResult copy(CurrentUser user, String trxNo, TransferStage stage, CopyStep step, String status) {
        UserScope s = scopes.scopeOf(user);
        if (!s.hasOwnWarehouse()) {
            throw ApiException.forbidden("no_own_warehouse",
                    "Only users with their own warehouse (different from the order warehouse) may do this.");
        }
        TransferHeader h = header(trxNo, s);
        requireStage(h, stage);
        if (step == CopyStep.RECEIVE) {
            requireTarget(h, s);
        } else {
            requireSource(h, s);
        }
        locks.requireHeldBy(user, h.trxNo());
        requireOpen(h);
        String error = ErpCalls.get(() -> docs.copyToNextStage(step, h.trxNo(), user.userId(), user.deviceId()));
        ErpCalls.requireNoMessage(error);
        log.info("User {} ran {} on {} {}", user.userId(), step, stage, h.trxNo());
        return new DocumentResult(h.trxNo(), status);
    }

    private TransferHeader header(String trxNo, UserScope s) {
        return docs.findForWarehouse(trxNo, s.company().trim(), ownWarehouse(s)).orElseThrow(() ->
                ApiException.notFound("transfer_not_found", "No such transfer from or to your warehouse."));
    }

    private static String ownWarehouse(UserScope s) {
        if (s.warehouse().isBlank()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_warehouse_configured",
                    "No warehouse is set for this user in the ERP (PARAM_WHS).");
        }
        return s.warehouse().trim();
    }

    private static void requireStage(TransferHeader h, TransferStage stage) {
        if (h.stage() != stage) {
            throw ApiException.conflict("wrong_stage",
                    "This step is not possible for a transfer " + h.stage().name().toLowerCase() + ".",
                    Map.of("stage", h.stage().name()));
        }
    }

    private static void requireTarget(TransferHeader h, UserScope s) {
        if (!s.warehouse().trim().equalsIgnoreCase(h.targetWarehouseCode())) {
            throw ApiException.forbidden("not_target_warehouse", "Only the receiving warehouse may do this.");
        }
    }

    private static void requireSource(TransferHeader h, UserScope s) {
        if (!s.warehouse().trim().equalsIgnoreCase(h.sourceWarehouseCode())) {
            throw ApiException.forbidden("not_source_warehouse", "Only the supplying warehouse may do this.");
        }
    }

    private static void requireOpen(TransferHeader h) {
        if (h.recStatus() != 3) {
            throw ApiException.conflict("transfer_not_open", "The transfer is not open (approved) in the ERP.",
                    Map.of("recStatus", h.recStatus()));
        }
    }

    public record TransferDetail(TransferHeader transfer, List<TransferLine> lines) {
    }
}
