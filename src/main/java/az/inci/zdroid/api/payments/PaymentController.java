package az.inci.zdroid.api.payments;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.IdempotencyStore;
import az.inci.zdroid.api.common.IdempotentWriter.Outcome;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentDetail;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentRequest;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentResult;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Payments")
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private static final long MAX_RANGE_DAYS = 366;

    private final PaymentService service;
    private final PaymentRepository repo;

    public PaymentController(PaymentService service, PaymentRepository repo) {
        this.service = service;
        this.repo = repo;
    }

    /**
     * Replaces {@code sendInvoicePayments} / {@code sendDepositPayments}. One payment (one
     * customer) per request, with an {@code Idempotency-Key} kept in the device outbox; retries
     * are safe and answered with {@code Idempotent-Replayed: true}.
     */
    @Operation(summary = "Submit a payment collected from a customer (against invoices, or a deposit)")
    @PostMapping
    public ResponseEntity<PaymentResult> submit(
            @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Unique per payment, e.g. a UUID; reuse it only for retries")
            @RequestHeader(IdempotencyStore.HEADER) String idempotencyKey,
            @Valid @RequestBody PaymentRequest payment) {
        Outcome<PaymentResult> outcome = service.submit(CurrentUser.from(jwt), idempotencyKey, payment);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(IdempotencyStore.REPLAYED_HEADER, String.valueOf(outcome.replayed()))
                .body(outcome.result());
    }

    /** Replaces {@code getPaymentInfo}. Only the caller's own payments. */
    @Operation(summary = "My collections per customer, kind and currency")
    @GetMapping("/summary")
    public List<PaymentSummary> summary(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        checkRange(from, to);
        return repo.findSummary(CurrentUser.from(jwt).userId(), from, to);
    }

    /** Replaces {@code getPaymentInfoDetail}. Only the caller's own payments. */
    @Operation(summary = "My individual payments from one customer in one currency")
    @GetMapping
    public List<PaymentDetail> details(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam String customer,
            @RequestParam String currency) {
        checkRange(from, to);
        return repo.findDetails(CurrentUser.from(jwt).userId(), from, to, customer, currency);
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            throw ApiException.badRequest("invalid_date_range", "'to' must not be before 'from'.");
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            throw ApiException.badRequest("date_range_too_long", "Date range may be at most " + MAX_RANGE_DAYS + " days.");
        }
    }
}
