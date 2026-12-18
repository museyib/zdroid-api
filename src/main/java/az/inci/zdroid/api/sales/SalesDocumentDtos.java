package az.inci.zdroid.api.sales;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public final class SalesDocumentDtos {

    private SalesDocumentDtos() {
    }

    /**
     * A document created on the device. Company, branch and the device id are not part of it:
     * they come from the user's ERP settings and the access token.
     *
     * @param documentNo     the device's own number (legacy: device code + yyyyMMddHHmmss), stored as SYSTEM_NO
     * @param date           when the document was created on the device
     * @param salesUnitCode  SBE the sale is booked to; must be in the user's hierarchy
     * @param warehouseCode  for SALE / SALE_OVER_DISCOUNT this must be the user's own warehouse
     * @param payMethod      CSH or BANK; may be omitted for orders and returns
     * @param taxCode        VAT code chosen on the device, e.g. V18 or V0
     */
    public record SalesDocumentRequest(
            @NotNull SalesDocumentType type,
            @NotBlank @Size(max = 30) @Pattern(regexp = "[A-Za-z0-9_-]+") String documentNo,
            @NotNull LocalDateTime date,
            @NotBlank @Size(max = 20) String customerCode,
            @NotBlank @Size(max = 20) String salesUnitCode,
            @NotBlank @Size(max = 20) String warehouseCode,
            @Size(max = 500) String note,
            PayMethod payMethod,
            @NotBlank @Size(max = 10) String taxCode,
            @NotEmpty @Size(max = 500) List<@Valid @NotNull Line> lines) {
    }

    /**
     * @param price      unit price before discount, from the customer's price list
     * @param discount   line discount in percent
     * @param prevTrxId  for returns: the sales invoice line being returned
     * @param prevTrxNo  for returns: the sales invoice being returned
     *
     * <p>No unit cost: the server takes it from the price list (M01), as the legacy app did locally.
     */
    public record Line(
            @NotBlank @Size(max = 50) String itemCode,
            @NotNull @Positive @DecimalMax("999999999") BigDecimal quantity,
            @NotNull @PositiveOrZero @DecimalMax("999999999") BigDecimal price,
            @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal discount,
            @PositiveOrZero Integer prevTrxId,
            @Size(max = 30) String prevTrxNo) {
    }

    public enum PayMethod {
        CSH,
        BANK
    }

    /**
     * @param type              the type the document was created as: for van sales the server decides
     *                          between SALE and SALE_OVER_DISCOUNT, whatever the device sent
     * @param status            SUBMITTED: the ERP accepted the document (it may still need approval there)
     * @param overDiscountItems for SALE_OVER_DISCOUNT: the items whose price is below what the price list allows
     */
    public record SalesDocumentResult(String documentNo, SalesDocumentType type, String status,
                                      List<String> overDiscountItems) {
    }
}
