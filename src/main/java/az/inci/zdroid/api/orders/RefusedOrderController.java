package az.inci.zdroid.api.orders;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cancelling sale orders refused in picking, from the order-status screen. The order itself is read
 * with {@code GET /reports/documents/{trxNo}}.
 */
@Tag(name = "Refused orders")
@RestController
@RequestMapping("/api/v1/refused-orders/{trxNo}")
public class RefusedOrderController {

    private final RefusedOrderService service;

    public RefusedOrderController(RefusedOrderService service) {
        this.service = service;
    }

    @Operation(summary = "Who has the order open")
    @GetMapping("/lock")
    public LockStatus lockStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lockStatus(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Open the order (409 document_locked if someone else has it)")
    @PostMapping("/lock")
    public LockStatus lock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Close the order (release my lock)")
    @DeleteMapping("/lock")
    public LockStatus unlock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.unlock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Cancel an order refused in picking (cancelSaleOrder)")
    @PostMapping("/cancel")
    public DocumentResult cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.cancel(CurrentUser.from(jwt), trxNo);
    }
}
