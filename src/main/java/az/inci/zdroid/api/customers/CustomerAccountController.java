package az.inci.zdroid.api.customers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.customers.CustomerAccountService.AccountValue;
import az.inci.zdroid.api.customers.CustomerAccountService.LocationResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Customers")
@RestController
@RequestMapping("/api/v1/customers/{code}")
public class CustomerAccountController {

    private final CustomerAccountService service;

    public CustomerAccountController(CustomerAccountService service) {
        this.service = service;
    }

    /** Also restores credit limits the ERP held back until the location was recorded. */
    @Operation(summary = "Record the customer's delivery point (addLocation)")
    @PutMapping("/location")
    public LocationResult saveLocation(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                       @Valid @RequestBody Location body) {
        return service.saveLocation(CurrentUser.from(jwt), code, body.latitude(), body.longitude());
    }

    @Operation(summary = "Set the credit limit with a sales unit (updateCreditLimit); credit-limit editors")
    @PutMapping("/accounts/{salesUnit}/credit-limit")
    public AccountValue creditLimit(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                    @PathVariable String salesUnit, @Valid @RequestBody Amount body) {
        return service.setCreditLimit(CurrentUser.from(jwt), code, salesUnit, body.amount());
    }

    @Operation(summary = "Set the monthly sale target (updateSaleTarget); branch managers")
    @PutMapping("/accounts/{salesUnit}/sale-target")
    public AccountValue saleTarget(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                   @PathVariable String salesUnit, @Valid @RequestBody Amount body) {
        return service.setSaleTarget(CurrentUser.from(jwt), code, salesUnit, body.amount());
    }

    @Operation(summary = "Set the monthly payment target (updatePaymentTarget); branch managers")
    @PutMapping("/accounts/{salesUnit}/payment-target")
    public AccountValue paymentTarget(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                      @PathVariable String salesUnit, @Valid @RequestBody Amount body) {
        return service.setPaymentTarget(CurrentUser.from(jwt), code, salesUnit, body.amount());
    }

    /**
     * Any number of decimals is taken: a phone reports a double, such as 40.40931234567891. The
     * service keeps seven (about a centimetre).
     */
    public record Location(@NotNull @DecimalMin("-90") @DecimalMax("90") BigDecimal latitude,
                           @NotNull @DecimalMin("-180") @DecimalMax("180") BigDecimal longitude) {
    }

    public record Amount(@NotNull @DecimalMin("0") @Digits(integer = 13, fraction = 2) BigDecimal amount) {
    }
}
