package az.inci.zdroid.api.transfers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.IdempotencyStore;
import az.inci.zdroid.api.common.IdempotentWriter.Outcome;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.AmountLimit;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.WarehouseTransferRequest;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.WarehouseTransferResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Warehouse transfers")
@RestController
@RequestMapping("/api/v1/warehouse-transfers")
public class WarehouseTransferController {

    private final WarehouseTransferService service;

    public WarehouseTransferController(WarehouseTransferService service) {
        this.service = service;
    }

    /** Replaces {@code sendWhsTransfer} + {@code commitWhsTransfer}: one transfer (one warehouse pair) per request. */
    @Operation(summary = "Request a transfer between my warehouse and another one")
    @PostMapping
    public ResponseEntity<WarehouseTransferResult> submit(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Unique per transfer, e.g. a UUID; reuse it only for retries")
            @RequestHeader(IdempotencyStore.HEADER) String idempotencyKey,
            @Valid @RequestBody WarehouseTransferRequest transfer) {
        Outcome<WarehouseTransferResult> outcome = service.submit(CurrentUser.from(jwt), idempotencyKey, transfer);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(IdempotencyStore.REPLAYED_HEADER, String.valueOf(outcome.replayed()))
                .body(outcome.result());
    }

    /** Replaces {@code getWhsAmountInfo}. */
    @Operation(summary = "Value limit of my warehouse and how much of it is still free")
    @GetMapping("/amount-limit")
    public AmountLimit amountLimit(@AuthenticationPrincipal Jwt jwt) {
        return service.amountLimit(CurrentUser.from(jwt));
    }
}
