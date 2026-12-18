package az.inci.zdroid.api.invoices;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.invoices.EInvoiceRequestService.EInvoiceRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Invoices")
@RestController
@RequestMapping("/api/v1/invoices")
public class EInvoiceRequestController {

    private final EInvoiceRequestService service;

    public EInvoiceRequestController(EInvoiceRequestService service) {
        this.service = service;
    }

    /** Safe to repeat: an open request for the invoice is returned instead of making another. */
    @Operation(summary = "Request an e-invoice for a bank-paid, untaxed sales invoice (copyToVhf)")
    @PostMapping("/{trxNo}/e-invoice-request")
    public EInvoiceRequest request(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.request(CurrentUser.from(jwt), trxNo);
    }
}
