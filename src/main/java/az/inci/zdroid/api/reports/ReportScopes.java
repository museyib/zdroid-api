package az.inci.zdroid.api.reports;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * What a report may show, decided on the server. Legacy took the sales unit, customer and warehouse
 * from the app and checked none of them. Here:
 * <ul>
 *   <li>a requested sales unit must be in the user's hierarchy; without one, the user's whole
 *       hierarchy is used (ERP functions that take a single unit need one chosen when the user has
 *       several roots);</li>
 *   <li>a customer must be assigned to the user's sales units;</li>
 *   <li>the legacy "0 = all sales units" is gone, and a user without sales units gets 403: an
 *       empty list would make FN_GET_SBE_HIERARCHY_FROM_LIST return every unit.</li>
 * </ul>
 */
@Component
class ReportScopes {

    /** Longest period a report may cover; the ERP functions behind them are heavy. */
    static final long MAX_DAYS = 366;

    private final UserScopeService scopes;
    private final ScopeRepository checks;

    ReportScopes(UserScopeService scopes, ScopeRepository checks) {
        this.scopes = scopes;
        this.checks = checks;
    }

    UserScope of(CurrentUser user) {
        return scopes.scopeOf(user);
    }

    UserScope withUnits(CurrentUser user) {
        UserScope s = scopes.scopeOf(user);
        if (!s.hasSalesUnits()) {
            throw ApiException.forbidden("no_sales_units", "This user has no sales units in the ERP.");
        }
        return s;
    }

    /**
     * Rows from ERP procedures that scope by user id themselves (SP_BP_OPEN_DOCS, SP_BP_DELIVERS),
     * kept only if their sales unit is in the user's hierarchy or their warehouse is the user's.
     * The procedures pass PARAM_MANAGER to FN_GET_SBE_HIERARCHY_FROM_LIST unchecked, so a user
     * whose PARAM_MANAGER is empty would otherwise see every sales unit's documents.
     */
    <T> List<T> visibleRows(UserScope s, List<T> rows, Function<T, String> salesUnit, Function<T, String> warehouse) {
        if (rows.isEmpty()) {
            return rows;
        }
        Set<String> units = s.hasSalesUnits() ? checks.salesUnitCodes(s.salesUnitList()) : Set.of();
        String whs = s.warehouse() == null ? "" : s.warehouse().trim();
        return rows.stream()
                .filter(r -> {
                    String unit = salesUnit.apply(r);
                    String rowWhs = warehouse.apply(r);
                    return (unit != null && units.contains(unit.trim()))
                            || (!whs.isEmpty() && rowWhs != null && whs.equals(rowWhs.trim()));
                })
                .toList();
    }

    /** Every sales unit code in the user's hierarchy (the roots and all units under them). */
    Set<String> unitCodes(UserScope s) {
        return checks.salesUnitCodes(s.salesUnitList());
    }

    /** The requested unit if it is in the user's hierarchy, otherwise all of the user's units. */
    String unitOrAll(UserScope s, String salesUnit) {
        if (salesUnit == null || salesUnit.isBlank()) {
            return String.join(",", s.salesUnits());
        }
        return checkedUnit(s, salesUnit);
    }

    /** For ERP functions that take one unit: the requested one, or the user's only root. */
    String singleUnit(UserScope s, String salesUnit) {
        if (salesUnit == null || salesUnit.isBlank()) {
            if (s.salesUnits().size() == 1) {
                return s.salesUnits().getFirst();
            }
            throw new ApiException(HttpStatus.BAD_REQUEST, "sales_unit_required",
                    "Choose one of your sales units for this report.", Map.of("salesUnits", s.salesUnits()));
        }
        return checkedUnit(s, salesUnit);
    }

    boolean unitInScope(UserScope s, String salesUnit) {
        return salesUnit != null && checks.salesUnitInScope(s.salesUnitList(), salesUnit.trim());
    }

    void requireCustomer(UserScope s, String customer) {
        if (!checks.customerInScope(s.salesUnitList(), customer)) {
            throw ApiException.forbidden("customer_not_allowed", "This customer is not assigned to your sales units.");
        }
    }

    static String company(UserScope s) {
        String company = s.company().trim();
        if (company.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_company_configured",
                    "No company is set for this user in the ERP (PARAM_COMPANY).");
        }
        return company;
    }

    static void checkPeriod(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            throw ApiException.badRequest("invalid_period", "'from' must not be after 'to'.");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw ApiException.badRequest("period_too_long", "A report may cover at most " + MAX_DAYS + " days.");
        }
    }

    static void checkYear(int year) {
        if (year < 2000 || year > 2100) {
            throw ApiException.badRequest("invalid_year", "Year out of range.");
        }
    }

    private String checkedUnit(UserScope s, String salesUnit) {
        String unit = salesUnit.trim();
        if (!checks.salesUnitInScope(s.salesUnitList(), unit)) {
            throw ApiException.forbidden("sales_unit_not_allowed", "This sales unit is not one of yours.");
        }
        return unit;
    }
}
