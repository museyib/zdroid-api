package az.inci.zdroid.api.requests;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentLine;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LineChange;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentDtos.NewLine;
import az.inci.zdroid.api.requests.SaleRequestRepository.RequestSummary;
import az.inci.zdroid.api.requests.SaleRequestService.SaleRequestDetail;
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

@Tag(name = "Sale requests")
@RestController
@RequestMapping("/api/v1/sale-requests")
public class SaleRequestController {

    private final SaleRequestService service;

    public SaleRequestController(SaleRequestService service) {
        this.service = service;
    }

    @Operation(summary = "Open sale requests of my warehouse and sales units")
    @GetMapping("/open")
    public List<RequestSummary> open(@AuthenticationPrincipal Jwt jwt) {
        return service.open(CurrentUser.from(jwt));
    }

    @Operation(summary = "A sale request with its lines not yet copied into an order")
    @GetMapping("/{trxNo}")
    public SaleRequestDetail get(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.get(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Who has the request open")
    @GetMapping("/{trxNo}/lock")
    public LockStatus lockStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lockStatus(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Open the request for editing (409 document_locked if someone else has it)")
    @PostMapping("/{trxNo}/lock")
    public LockStatus lock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Close the request (release my lock)")
    @DeleteMapping("/{trxNo}/lock")
    public LockStatus unlock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.unlock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Add an item, priced from the request's price list; returns the request's open lines")
    @PostMapping("/{trxNo}/lines")
    public List<DocumentLine> addLine(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                      @Valid @RequestBody NewLine line) {
        return service.addLine(CurrentUser.from(jwt), trxNo, line);
    }

    @Operation(summary = "Change quantity and discount of a line; returns the request's open lines")
    @PutMapping("/{trxNo}/lines/{lineId}")
    public List<DocumentLine> changeLine(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                         @PathVariable long lineId, @Valid @RequestBody LineChange change) {
        return service.changeLine(CurrentUser.from(jwt), trxNo, lineId, change);
    }

    @Operation(summary = "Delete a line; returns the request's remaining open lines")
    @DeleteMapping("/{trxNo}/lines/{lineId}")
    public List<DocumentLine> deleteLine(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                         @PathVariable long lineId) {
        return service.deleteLine(CurrentUser.from(jwt), trxNo, lineId);
    }

    @Operation(summary = "Cancel the request (branch managers only)")
    @PostMapping("/{trxNo}/cancel")
    public DocumentResult cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.cancel(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Turn the request into a sale order (branch managers only)")
    @PostMapping("/{trxNo}/convert-to-order")
    public DocumentResult convertToOrder(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.convertToOrder(CurrentUser.from(jwt), trxNo);
    }
}
