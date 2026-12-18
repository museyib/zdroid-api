package az.inci.zdroid.api.orders;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentLine;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LineChange;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.orders.SaleOrderApprovalService.SaleOrderDetail;
import az.inci.zdroid.api.orders.SaleOrderRepository.OrderHeader;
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

@Tag(name = "Sale order approval")
@RestController
@RequestMapping("/api/v1/sale-orders")
public class SaleOrderApprovalController {

    private final SaleOrderApprovalService service;

    public SaleOrderApprovalController(SaleOrderApprovalService service) {
        this.service = service;
    }

    @Operation(summary = "Sale orders awaiting approval (order approvers only)")
    @GetMapping("/awaiting-approval")
    public List<OrderHeader> awaitingApproval(@AuthenticationPrincipal Jwt jwt) {
        return service.awaitingApproval(CurrentUser.from(jwt));
    }

    @Operation(summary = "A sale order with its lines, last prices and allowed discounts")
    @GetMapping("/{trxNo}")
    public SaleOrderDetail get(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.get(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Who has the order open")
    @GetMapping("/{trxNo}/lock")
    public LockStatus lockStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lockStatus(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Open the order for editing (409 document_locked if someone else has it)")
    @PostMapping("/{trxNo}/lock")
    public LockStatus lock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Close the order (release my lock)")
    @DeleteMapping("/{trxNo}/lock")
    public LockStatus unlock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.unlock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Change quantity and discount of a line; returns the order's lines as stored")
    @PutMapping("/{trxNo}/lines/{lineId}")
    public List<DocumentLine> changeLine(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                         @PathVariable long lineId, @Valid @RequestBody LineChange change) {
        return service.changeLine(CurrentUser.from(jwt), trxNo, lineId, change);
    }

    @Operation(summary = "Delete a line; returns the order's remaining lines")
    @DeleteMapping("/{trxNo}/lines/{lineId}")
    public List<DocumentLine> deleteLine(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                         @PathVariable long lineId) {
        return service.deleteLine(CurrentUser.from(jwt), trxNo, lineId);
    }

    @Operation(summary = "Approve the order")
    @PostMapping("/{trxNo}/approve")
    public DocumentResult approve(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.approve(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Cancel the order")
    @PostMapping("/{trxNo}/cancel")
    public DocumentResult cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.cancel(CurrentUser.from(jwt), trxNo);
    }
}
