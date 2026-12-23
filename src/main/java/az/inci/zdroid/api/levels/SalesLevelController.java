package az.inci.zdroid.api.levels;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.levels.SalesLevelRules.Level;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Sales levels")
@RestController
@RequestMapping("/api/v1/sales-levels")
public class SalesLevelController {

    private final SalesLevelService service;

    public SalesLevelController(SalesLevelService service) {
        this.service = service;
    }

    /**
     * Asked once per item while a document is written; the device then follows the price by itself.
     * Changes nothing; a POST only because it takes a list.
     */
    @Operation(summary = "Items' cost and sales level limits (Brend, Çeşid, Qeyri Çeşid)")
    @PostMapping
    public List<ItemLimits> limits(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody LimitsRequest request) {
        return service.limits(CurrentUser.from(jwt), request.itemCodes());
    }

    public record LimitsRequest(@NotEmpty @Size(max = 500) List<@NotBlank @Size(max = 50) String> itemCodes) {
    }

    /**
     * The ratio is the discounted price with VAT ÷ {@code unitCost}: below {@code low} NON_ASSORTMENT, above
     * {@code high} BRAND, between them ASSORTMENT.
     *
     * @param unitCost null or 0: the item has no cost, which the report counts as NON_ASSORTMENT
     * @param low      null when the item has no level (unknown, or a brand the report leaves out)
     * @param high     null when the item is never BRAND (Alınma)
     * @param atLow    the level exactly at {@code low}; null when that is not decided
     */
    public record ItemLimits(String itemCode, BigDecimal unitCost, BigDecimal low, BigDecimal high, Level atLow) {
    }
}
