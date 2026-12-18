package az.inci.zdroid.api.counts;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class StockCountDtos {

    private StockCountDtos() {
    }

    /**
     * WHS_DOC.PICK_STATUS of a stock count (TRX_TYPE_ID 7): {@code N} assigned but not started,
     * {@code I} taken by a device (legacy "wait"). Anything else means the ERP has moved on.
     */
    public enum CountStatus {
        NOT_STARTED, IN_PROGRESS, CLOSED;

        static CountStatus fromPickStatus(String pickStatus) {
            if (pickStatus == null) {
                return CLOSED;
            }
            return switch (pickStatus.trim().toUpperCase()) {
                case "N" -> NOT_STARTED;
                case "I" -> IN_PROGRESS;
                default -> CLOSED;
            };
        }
    }

    /**
     * A stock count assigned to the user. {@code blind}: the counter must not see the quantities
     * the ERP expects.
     */
    public record StockCountSummary(String trxNo, LocalDate date, String description, String warehouseCode,
                                    boolean blind, CountStatus status) {
    }

    public record StockCount(String trxNo, LocalDate date, String description, String warehouseCode,
                             boolean blind, CountStatus status, List<StockCountLine> lines) {
    }

    /**
     * @param expectedQuantity what the ERP has on stock; {@code null} for a blind count
     * @param countedQuantity  quantity already posted for this item in the ERP
     */
    public record StockCountLine(String itemCode, String itemName, String barcode, BigDecimal expectedQuantity,
                                 BigDecimal countedQuantity) {
    }

    /** The counted quantities for one stock count; replaces anything uploaded for it earlier. */
    public record StockCountResultRequest(
            @NotNull @Size(min = 1, max = 10000) List<@Valid @NotNull CountedItem> lines) {
    }

    public record CountedItem(
            @NotBlank @Size(max = 50) String itemCode,
            @NotNull @PositiveOrZero @DecimalMax("999999999") BigDecimal quantity) {
    }

    public record StockCountResult(String trxNo, int lineCount, String status) {
    }
}
