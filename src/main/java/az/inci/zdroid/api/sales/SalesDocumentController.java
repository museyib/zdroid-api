package az.inci.zdroid.api.sales;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.IdempotencyStore;
import az.inci.zdroid.api.sales.SalesDocumentDtos.SalesDocumentRequest;
import az.inci.zdroid.api.sales.SalesDocumentDtos.SalesDocumentResult;
import az.inci.zdroid.api.common.IdempotentWriter.Outcome;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Sales documents")
@RestController
@RequestMapping("/api/v1/sales-documents")
public class SalesDocumentController {

    public static final String REPLAYED_HEADER = IdempotencyStore.REPLAYED_HEADER;

    private final SalesDocumentService service;

    public SalesDocumentController(SalesDocumentService service) {
        this.service = service;
    }

    /**
     * Replaces {@code createSaleDoc}. Send one document per request with a fresh
     * {@code Idempotency-Key} (a UUID stored with the document in the device outbox). Retrying with
     * the same key and body is always safe: the original answer is returned with
     * {@code Idempotent-Replayed: true} and no second document is created.
     *
     * <p>Errors: 422 {@code erp_rejected} carries the ERP's own message for the user; 403 when the
     * customer, sales unit or warehouse is outside the user's scope; 503 {@code upload_in_progress}
     * when another upload of the same user is running (retry later).
     */
    @Operation(summary = "Submit a sales document (order, sale, return) created on the device")
    @PostMapping
    public ResponseEntity<SalesDocumentResult> submit(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Unique per document, e.g. a UUID; reuse it only for retries")
            @RequestHeader(IdempotencyStore.HEADER) String idempotencyKey,
            @Valid @RequestBody SalesDocumentRequest document) {
        Outcome<SalesDocumentResult> outcome = service.submit(CurrentUser.from(jwt), idempotencyKey, document);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(REPLAYED_HEADER, String.valueOf(outcome.replayed()))
                .body(outcome.result());
    }
}
