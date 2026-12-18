package az.inci.zdroid.api.masterdata;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.masterdata.MasterDataRepository.ExchangeRate;
import az.inci.zdroid.api.masterdata.MasterDataRepository.SalesUnit;
import az.inci.zdroid.api.masterdata.MasterDataRepository.Warehouse;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Master data")
@RestController
@RequestMapping("/api/v1")
public class MasterDataController {

    private final MasterDataRepository repo;
    private final UserScopeService scopes;
    private final ZdroidProperties props;

    public MasterDataController(MasterDataRepository repo, UserScopeService scopes, ZdroidProperties props) {
        this.repo = repo;
        this.scopes = scopes;
        this.props = props;
    }

    @Operation(summary = "Active warehouses")
    @GetMapping("/warehouses")
    public List<Warehouse> warehouses() {
        return repo.findActiveWarehouses(props.masterData().excludedWarehouses());
    }

    /**
     * The caller's own sales-unit (SBE) hierarchy. The roots come from the user's ERP settings, not
     * from the request, so a user can only ever see their own subtree.
     */
    @Operation(summary = "Sales units (SBE) the current user may act for")
    @GetMapping("/sales-units")
    public List<SalesUnit> salesUnits(@AuthenticationPrincipal Jwt jwt) {
        UserScope scope = scopes.scopeOf(CurrentUser.from(jwt));
        if (!scope.hasSalesUnits()) {
            return List.of();
        }
        return repo.findSalesUnitHierarchy(String.join(",", scope.salesUnits()));
    }

    @Operation(summary = "Exchange rates between two dates (inclusive)")
    @GetMapping("/exchange-rates")
    public List<ExchangeRate> exchangeRates(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (to.isBefore(from)) {
            throw ApiException.badRequest("invalid_date_range", "'to' must not be before 'from'.");
        }
        Duration max = props.masterData().maxExchangeRateRange();
        if (Duration.between(from.atStartOfDay(), to.atStartOfDay()).compareTo(max) > 0) {
            throw ApiException.badRequest("date_range_too_long",
                    "Date range may be at most " + max.toDays() + " days.");
        }
        return repo.findExchangeRates(from, to);
    }
}
