package az.inci.zdroid.api.payments;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class PaymentDtos {

    private PaymentDtos() {
    }

    /** Legacy wording on the device: "Qaimə ilə ödəniş" (against invoices) and "Deposit". */
    public enum PaymentKind {
        /** Cash collected against open invoices (legacy sendInvoicePayments, ANDROID_PAYMENTS). */
        INVOICE("SP_CREATE_OCSH_DOC_FROM_ANDROID_PAYMENTS"),
        /** Advance payment not tied to an invoice (legacy sendDepositPayments, ANDROID_DIRECT_PAYMENTS). */
        DEPOSIT("SP_CREATE_OCSH_DOC_FROM_ANDROID_DIRECT_PAYMENTS");

        private final String procedure;

        PaymentKind(String procedure) {
            this.procedure = procedure;
        }

        public String procedure() {
            return procedure;
        }
    }

    /**
     * One collection from one customer. For {@code INVOICE} the money is split over
     * {@code invoices} and {@code amount} must be omitted; for {@code DEPOSIT} give {@code amount}
     * and no invoices.
     *
     * @param date             the day the money was received (ERP PAYMENT_DATE)
     * @param currency         currency of the money received, e.g. AZN
     * @param exchangeRate     rate of {@code currency} (1 for the local currency)
     * @param exchangeRateCode ERP rate type, e.g. STD
     */
    public record PaymentRequest(
            @NotNull PaymentKind kind,
            @NotBlank @Size(max = 20) String customerCode,
            @NotBlank @Size(max = 20) String salesUnitCode,
            @NotNull LocalDate date,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @NotNull @Positive @DecimalMax("1000000") BigDecimal exchangeRate,
            @NotBlank @Size(max = 10) String exchangeRateCode,
            @Positive @DecimalMax("999999999") BigDecimal amount,
            @Size(max = 200) List<@Valid @NotNull InvoiceAllocation> invoices) {
    }

    /**
     * Part of a payment applied to one open invoice. The invoice fields are the device's copy from
     * {@code GET /open-invoices}, stored with the payment exactly as the legacy app did.
     *
     * @param amount amount of this payment applied to the invoice, in the payment currency
     */
    public record InvoiceAllocation(
            @NotNull @Positive Long trxId,
            @NotBlank @Size(max = 30) String trxNo,
            @NotNull LocalDate trxDate,
            @NotNull Integer trxTypeId,
            @NotNull BigDecimal openAmount,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @NotNull @Positive BigDecimal exchangeRate,
            @NotBlank @Size(max = 10) String exchangeRateCode,
            @NotNull @Positive @DecimalMax("999999999") BigDecimal amount) {
    }

    /** @param status SUBMITTED: the ERP accepted the payment and created its cash document(s). */
    public record PaymentResult(PaymentKind kind, String customerCode, BigDecimal amount, String currency,
                                String status) {
    }

    /** One line of the legacy "payment info" screen: total collected per customer, kind and currency. */
    public record PaymentSummary(String customerCode, String customerName, PaymentKind kind, BigDecimal amount,
                                 String currency) {
    }

    /**
     * @param receivedAt     when the ERP processed the upload (SERVER_DATE)
     * @param cashDocumentNo the ERP cash document created for it (NEXT_TRX_NO)
     */
    public record PaymentDetail(PaymentKind kind, BigDecimal amount, String currency, LocalDateTime receivedAt,
                                String cashDocumentNo) {
    }
}
