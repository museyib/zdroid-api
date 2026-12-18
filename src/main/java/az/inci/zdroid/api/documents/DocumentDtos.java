package az.inci.zdroid.api.documents;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDateTime;

public final class DocumentDtos {

    private DocumentDtos() {
    }

    /**
     * Who is editing an ERP document right now (BMS_FORM_LOCKS, shared with the desktop ERP).
     *
     * @param mine true when the caller holds the lock
     */
    public record LockStatus(String trxNo, boolean locked, boolean mine, String lockedBy, String lockedByName,
                             LocalDateTime lockedAt) {

        public static LockStatus unlocked(String trxNo) {
            return new LockStatus(trxNo, false, false, null, null, null);
        }
    }

    /**
     * One item line of a sale order or sale request.
     *
     * @param lineId            ERP TRX_ID of the line; use it to edit or delete the line
     * @param discount          discount ratio in percent
     * @param discountAmount    discount in the document currency
     * @param maxDiscount       highest discount the P01 price list allows for the item; null if it has no P01 price
     * @param lastSalePrice     last price this customer paid for the item (sale orders only)
     * @param lastPurchasePrice last purchase price of the item (sale orders only)
     */
    public record DocumentLine(long lineId, String itemCode, String itemName, BigDecimal quantity, BigDecimal price,
                               BigDecimal discount, BigDecimal discountAmount, BigDecimal taxAmount, String taxCode,
                               BigDecimal maxDiscount, BigDecimal lastSalePrice, BigDecimal lastPurchasePrice) {
    }

    /**
     * New quantity and discount for a line; the ERP procedure recalculates the amounts. The limits
     * are the procedures' parameter types (DECIMAL(10,3) quantity, DECIMAL(5,3) discount): a discount
     * of 100 would fail there with an arithmetic overflow.
     */
    public record LineChange(
            @NotNull @Positive @DecimalMax("9999999") BigDecimal quantity,
            @NotNull @PositiveOrZero @DecimalMax("99.999") BigDecimal discount) {
    }

    /**
     * An item added to a sale request. The price comes from the request's price list on the server.
     * The limits are the procedure's parameter types: DECIMAL(10,3) quantity, DECIMAL(5,3) discount,
     * VARCHAR(10) item code.
     */
    public record NewLine(
            @NotBlank @Size(max = 10) String itemCode,
            @NotNull @Positive @DecimalMax("9999999") BigDecimal quantity,
            @NotNull @PositiveOrZero @DecimalMax("99.999") BigDecimal discount) {
    }

    /** New quantity for a transfer order line. */
    public record QuantityChange(@NotNull @Positive @DecimalMax("999999999") BigDecimal quantity) {
    }

    /** What the receiving warehouse counted on a shipment line; at most the line's open quantity. */
    public record PickedChange(@NotNull @PositiveOrZero @DecimalMax("999999999") BigDecimal pickedQuantity) {
    }

    /** Answer to a state change such as approve or cancel. */
    public record DocumentResult(String trxNo, String status) {
    }
}
