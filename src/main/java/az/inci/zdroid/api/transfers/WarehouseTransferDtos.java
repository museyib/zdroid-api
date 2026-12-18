package az.inci.zdroid.api.transfers;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

public final class WarehouseTransferDtos {

    private WarehouseTransferDtos() {
    }

    /**
     * A request to move goods between the user's own warehouse and another one, in either
     * direction. The ERP turns it into a transfer request document.
     */
    public record WarehouseTransferRequest(
            @NotBlank @Size(max = 20) String fromWarehouse,
            @NotBlank @Size(max = 20) String toWarehouse,
            @NotNull @Size(min = 1, max = 1000) List<@Valid @NotNull Line> lines) {
    }

    public record Line(
            @NotBlank @Size(max = 50) String itemCode,
            @NotNull @Positive @DecimalMax("999999999") BigDecimal quantity) {
    }

    public record WarehouseTransferResult(String fromWarehouse, String toWarehouse, int lineCount, String status) {
    }

    /**
     * Legacy {@code getWhsAmountInfo}: the value of goods the warehouse may hold, and how much of
     * that is still free.
     */
    public record AmountLimit(String warehouseCode, BigDecimal maxAmount, BigDecimal remainingAmount) {
    }
}
