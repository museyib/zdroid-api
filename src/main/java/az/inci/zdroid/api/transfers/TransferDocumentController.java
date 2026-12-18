package az.inci.zdroid.api.transfers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentResult;
import az.inci.zdroid.api.documents.DocumentDtos.LockStatus;
import az.inci.zdroid.api.documents.DocumentDtos.PickedChange;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.TransferSummary;
import az.inci.zdroid.api.transfers.TransferDocumentService.TransferDetail;
import az.inci.zdroid.api.transfers.TransferLineRepository.TransferLine;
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

@Tag(name = "Transfer status")
@RestController
@RequestMapping("/api/v1/transfers")
public class TransferDocumentController {

    private final TransferDocumentService service;

    public TransferDocumentController(TransferDocumentService service) {
        this.service = service;
    }

    /** Replaces {@code getTransferStatus}. */
    @Operation(summary = "Requests, orders and incoming shipments of my warehouse, with direction and progress")
    @GetMapping
    public List<TransferSummary> list(@AuthenticationPrincipal Jwt jwt) {
        return service.list(CurrentUser.from(jwt));
    }

    /** Replaces {@code getTransferOut}. */
    @Operation(summary = "A transfer of my warehouse with its lines and barcodes")
    @GetMapping("/{trxNo}")
    public TransferDetail get(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.get(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Who has the transfer open")
    @GetMapping("/{trxNo}/lock")
    public LockStatus lockStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lockStatus(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Open the transfer for editing")
    @PostMapping("/{trxNo}/lock")
    public LockStatus lock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.lock(CurrentUser.from(jwt), trxNo);
    }

    @Operation(summary = "Close the transfer (release my lock)")
    @DeleteMapping("/{trxNo}/lock")
    public LockStatus unlock(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.unlock(CurrentUser.from(jwt), trxNo);
    }

    /** Replaces {@code updateInvInTransferOut}. */
    @Operation(summary = "Record the counted quantity of an incoming shipment line")
    @PutMapping("/{trxNo}/lines/{lineId}/picked")
    public List<TransferLine> setPicked(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                        @PathVariable long lineId, @Valid @RequestBody PickedChange change) {
        return service.setPicked(CurrentUser.from(jwt), trxNo, lineId, change);
    }

    /** Replaces {@code copyToIti}. */
    @Operation(summary = "Receive an incoming shipment into my warehouse")
    @PostMapping("/{trxNo}/receive")
    public DocumentResult receive(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.receive(CurrentUser.from(jwt), trxNo);
    }

    /** Replaces {@code copyToIro}. */
    @Operation(summary = "Turn a transfer request to my warehouse's stock into an order")
    @PostMapping("/{trxNo}/convert-to-order")
    public DocumentResult convertToOrder(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.convertToOrder(CurrentUser.from(jwt), trxNo);
    }

    /** Replaces {@code copyToIto}. */
    @Operation(summary = "Ship an approved transfer order out of my warehouse")
    @PostMapping("/{trxNo}/ship")
    public DocumentResult ship(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.ship(CurrentUser.from(jwt), trxNo);
    }
}
