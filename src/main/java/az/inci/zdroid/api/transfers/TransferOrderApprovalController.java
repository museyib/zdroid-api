package az.inci.zdroid.api.transfers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentDtos.QuantityChange;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.TransferOrderHeader;
import az.inci.zdroid.api.transfers.TransferLineRepository.TransferLine;
import az.inci.zdroid.api.transfers.TransferOrderApprovalService.TransferOrderDetail;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Transfer order approval")
@RestController
@RequestMapping("/api/v1/transfer-orders")
public class TransferOrderApprovalController {

    private final TransferOrderApprovalService service;

    public TransferOrderApprovalController(TransferOrderApprovalService service) {
        this.service = service;
    }

    @Operation(summary = "Transfer orders awaiting approval (order approvers only)")
    @GetMapping("/awaiting-approval")
    public List<TransferOrderHeader> awaitingApproval(@AuthenticationPrincipal Jwt jwt) {
        return service.awaitingApproval(CurrentUser.from(jwt));
    }

    @Operation(summary = "A transfer order with its lines")
    @GetMapping("/{trxNo}")
    public TransferOrderDetail get(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.get(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Who has the transfer order open")
    @GetMapping("/{trxNo}/lock")
    public LockStatus lockStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lockStatus(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Open the transfer order for editing")
    @PostMapping("/{trxNo}/lock")
    public LockStatus lock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Close the transfer order (release my lock)")
    @DeleteMapping("/{trxNo}/lock")
    public LockStatus unlock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.unlock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Change the quantity of a line; returns the order's lines as stored")
    @PutMapping("/{trxNo}/lines/{lineId}")
    public List<TransferLine> changeLine(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                         @PathVariable long lineId, @Valid @RequestBody QuantityChange change) {
        return service.changeLine(CurrentUser.from(jwt), trxNo, lineId, change);
    }

    @Operation(summary = "Delete a line; returns the order's remaining lines")
    @DeleteMapping("/{trxNo}/lines/{lineId}")
    public List<TransferLine> deleteLine(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                         @PathVariable long lineId) {
        return service.deleteLine(CurrentUser.from(jwt), trxNo, lineId);
    }

    @Operation(summary = "Approve the transfer order")
    @PostMapping("/{trxNo}/approve")
    public DocumentResult approve(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.approve(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Cancel the transfer order")
    @PostMapping("/{trxNo}/cancel")
    public DocumentResult cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.cancel(CurrentUser.from(jwt), trxNo);
    }
}
