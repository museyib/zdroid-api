package az.inci.zdroid.api.customers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.customers.CustomerRepository.Customer;
import az.inci.zdroid.api.customers.CustomerRepository.OpenInvoice;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customers and open invoices for the caller's sales units. Company and sales units come from the
 * user's ERP settings; a user with no sales units gets empty lists.
 */
@Tag(name = "Customers")
@RestController
@RequestMapping("/api/v1")
public class CustomerController {

    private final CustomerRepository repo;
    private final UserScopeService scopes;

    public CustomerController(CustomerRepository repo, UserScopeService scopes) {
        this.repo = repo;
        this.scopes = scopes;
    }

    @Operation(summary = "Customers of the user's sales units, with balance, price code and credit limit")
    @GetMapping("/customers")
    public List<Customer> customers(@AuthenticationPrincipal Jwt jwt) {
        UserScope scope = scopes.scopeOf(CurrentUser.from(jwt));
        String sbe = scope.salesUnitList().trim();
        if (sbe.isEmpty()) {
            return List.of();
        }
        return repo.findCustomers(scope.company(), sbe);
    }

    @Operation(summary = "Open (unpaid) invoices of the user's sales units")
    @GetMapping("/open-invoices")
    public List<OpenInvoice> openInvoices(@AuthenticationPrincipal Jwt jwt) {
        UserScope scope = scopes.scopeOf(CurrentUser.from(jwt));
        String sbe = scope.salesUnitList().trim();
        if (sbe.isEmpty()) {
            return List.of();
        }
        return repo.findOpenInvoices(sbe);
    }
}
