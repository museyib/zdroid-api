package az.inci.zdroid.api.customers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.ErpCalls;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import java.math.BigDecimal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Changes to a customer's delivery point, credit limit and targets. Legacy checked only the credit
 * limit (a hard-coded user list); anybody could record locations or set targets for any customer.
 * <ul>
 *   <li>location: the customer must be assigned to the user's sales units;</li>
 *   <li>credit limit: credit-limit editors, company-wide like the legacy admins;</li>
 *   <li>sale and payment targets: branch managers (PARAM_BRANCH_MANAGER, as the legacy app showed
 *       the buttons), for their own customers and sales units.</li>
 * </ul>
 * All are plain replacements, so repeating a request is harmless.
 */
@Service
public class CustomerAccountService {

    private static final Logger log = LoggerFactory.getLogger(CustomerAccountService.class);

    private final CustomerAccountRepository repo;
    private final ScopeRepository checks;
    private final UserScopeService scopes;
    private final ZdroidProperties props;

    public CustomerAccountService(CustomerAccountRepository repo, ScopeRepository checks, UserScopeService scopes,
                                  ZdroidProperties props) {
        this.repo = repo;
        this.checks = checks;
        this.scopes = scopes;
        this.props = props;
    }

    @Transactional
    public LocationResult saveLocation(CurrentUser user, String customer, BigDecimal lat, BigDecimal lon) {
        requireOwnCustomer(scopes.scopeOf(user), customer);
        BigDecimal latitude = coordinate(lat);
        BigDecimal longitude = coordinate(lon);
        if (latitude.signum() == 0 && longitude.signum() == 0) {
            throw ApiException.badRequest("invalid_location", "No location was taken (0, 0).");
        }
        ErpCalls.run(() -> repo.saveLocation(customer, latitude, longitude, user.userId()));
        log.info("User {} set the location of customer {}", user.userId(), customer);
        return new LocationResult(customer, latitude, longitude);
    }

    @Transactional
    public AccountValue setCreditLimit(CurrentUser user, String customer, String salesUnit, BigDecimal amount) {
        if (!props.permissions().isCreditLimitEditor(user.userId())) {
            throw ApiException.forbidden("not_credit_limit_editor", "You may not change credit limits.");
        }
        requireAccount(customer, salesUnit);
        ErpCalls.run(() -> repo.updateCreditLimit(customer, salesUnit, amount, user.userId(), user.deviceId()));
        log.info("User {} set the credit limit of {} / {} to {}", user.userId(), customer, salesUnit, amount);
        return new AccountValue(customer, salesUnit, amount);
    }

    @Transactional
    public AccountValue setSaleTarget(CurrentUser user, String customer, String salesUnit, BigDecimal amount) {
        requireTargetEditor(user, customer, salesUnit);
        ErpCalls.run(() -> repo.updateSaleTarget(customer, salesUnit, amount));
        log.info("User {} set the sale target of {} / {} to {}", user.userId(), customer, salesUnit, amount);
        return new AccountValue(customer, salesUnit, amount);
    }

    @Transactional
    public AccountValue setPaymentTarget(CurrentUser user, String customer, String salesUnit, BigDecimal amount) {
        requireTargetEditor(user, customer, salesUnit);
        ErpCalls.run(() -> repo.updatePaymentTarget(customer, salesUnit, amount));
        log.info("User {} set the payment target of {} / {} to {}", user.userId(), customer, salesUnit, amount);
        return new AccountValue(customer, salesUnit, amount);
    }

    /** Seven decimals (about a centimetre), without trailing zeros; the ERP keeps the text. */
    private static BigDecimal coordinate(BigDecimal v) {
        BigDecimal r = v.setScale(7, java.math.RoundingMode.HALF_UP).stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0) : r;
    }

    private void requireTargetEditor(CurrentUser user, String customer, String salesUnit) {
        UserScope s = scopes.scopeOf(user);
        if (!s.branchManager()) {
            throw ApiException.forbidden("not_branch_manager", "Only branch managers may change targets.");
        }
        requireOwnCustomer(s, customer);
        if (!checks.salesUnitInScope(s.salesUnitList(), salesUnit)) {
            throw ApiException.forbidden("sales_unit_not_allowed", "This sales unit is not one of yours.");
        }
        requireAccount(customer, salesUnit);
    }

    /** Never with an empty unit list: the ERP hierarchy function would then cover every unit. */
    private void requireOwnCustomer(UserScope s, String customer) {
        if (!s.hasSalesUnits()) {
            throw ApiException.forbidden("no_sales_units", "This user has no sales units in the ERP.");
        }
        if (!checks.customerInScope(s.salesUnitList(), customer)) {
            throw ApiException.forbidden("customer_not_allowed", "This customer is not assigned to your sales units.");
        }
    }

    private void requireAccount(String customer, String salesUnit) {
        if (!repo.accountExists(customer, salesUnit)) {
            throw ApiException.notFound("account_not_found", "The customer is not linked to this sales unit.");
        }
    }

    public record LocationResult(String customerCode, BigDecimal latitude, BigDecimal longitude) {
    }

    public record AccountValue(String customerCode, String salesUnitCode, BigDecimal value) {
    }
}
