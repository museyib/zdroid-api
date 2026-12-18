package az.inci.zdroid.api.sales;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.IdempotentWriter;
import az.inci.zdroid.api.common.IdempotentWriter.Outcome;
import az.inci.zdroid.api.sales.PricingRepository.ItemPrice;
import az.inci.zdroid.api.sales.SalesDocumentDtos.Line;
import az.inci.zdroid.api.sales.SalesDocumentDtos.SalesDocumentRequest;
import az.inci.zdroid.api.sales.SalesDocumentDtos.SalesDocumentResult;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserScope;
import az.inci.zdroid.api.user.UserScopeService;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Accepts a sales document from a device and creates it in the ERP. Compared with the legacy
 * {@code createSaleDoc}: one transaction, a per-user lock, idempotent retries (all via
 * {@link IdempotentWriter}), and server-side checks that the customer, sales unit, warehouse and
 * items are ones this user may use. The server also decides whether a van sale needs discount
 * approval ({@link DiscountPolicy}) and takes unit costs from the price list.
 */
@Service
public class SalesDocumentService {

    static final String OPERATION = "sales-document";

    private static final Logger log = LoggerFactory.getLogger(SalesDocumentService.class);

    private final IdempotentWriter writer;
    private final SalesDocumentRepository repo;
    private final ScopeRepository scopeChecks;
    private final UserScopeService scopes;
    private final PricingRepository pricing;

    public SalesDocumentService(IdempotentWriter writer, SalesDocumentRepository repo,
                                ScopeRepository scopeChecks, UserScopeService scopes, PricingRepository pricing) {
        this.writer = writer;
        this.repo = repo;
        this.scopeChecks = scopeChecks;
        this.scopes = scopes;
        this.pricing = pricing;
    }

    public Outcome<SalesDocumentResult> submit(CurrentUser user, String idempotencyKey, SalesDocumentRequest doc) {
        return writer.execute(user, idempotencyKey, OPERATION, doc, SalesDocumentResult.class, () -> {
            UserScope scope = scopes.scopeOf(user);
            validate(scope, doc);

            List<String> items = doc.lines().stream().map(Line::itemCode).distinct().toList();
            String priceCode = pricing.customerPriceCode(doc.customerCode()).orElse("");
            Map<String, ItemPrice> prices = pricing.findPrices(items, priceCode);
            Map<String, BigDecimal> unitCosts = new HashMap<>();
            prices.forEach((code, p) -> {
                if (p.unitCost() != null) {
                    unitCosts.put(code, p.unitCost());
                }
            });

            SalesDocumentType type = doc.type();
            List<String> overDiscount = List.of();
            if (type.isVanSale()) {
                overDiscount = DiscountPolicy.overDiscountItems(doc.lines(), prices);
                type = overDiscount.isEmpty() ? SalesDocumentType.SALE : SalesDocumentType.SALE_OVER_DISCOUNT;
                if (type != doc.type()) {
                    log.info("Sales document {}: sent as {}, created as {} (price code '{}', items {})",
                            doc.documentNo(), doc.type(), type, priceCode, overDiscount);
                }
            }

            repo.stage(user.userId(), scope.company(), scope.branch(), user.deviceId(), doc, type, unitCosts);
            repo.createDocument(user.userId(), type);
            log.info("Sales document {} ({}, {} lines) submitted by user {} from device {}",
                    doc.documentNo(), type, doc.lines().size(), user.userId(), user.deviceId());
            return new SalesDocumentResult(doc.documentNo(), type, "SUBMITTED", overDiscount);
        });
    }

    private void validate(UserScope scope, SalesDocumentRequest doc) {
        if (!scope.hasSalesUnits()) {
            throw ApiException.forbidden("no_sales_units", "This user has no sales units in the ERP.");
        }
        if (!scopeChecks.salesUnitInScope(scope.salesUnitList(), doc.salesUnitCode())) {
            throw ApiException.forbidden("sales_unit_not_allowed", "This sales unit is not one of yours.");
        }
        if (!scopeChecks.customerInScope(scope.salesUnitList(), doc.customerCode())) {
            throw ApiException.forbidden("customer_not_allowed", "This customer is not assigned to your sales units.");
        }
        if (doc.type().isVanSale()) {
            if (scope.warehouse().isBlank() || !scope.warehouse().trim().equalsIgnoreCase(doc.warehouseCode())) {
                throw ApiException.forbidden("warehouse_not_allowed", "Van sales must come from your own warehouse.");
            }
        } else if (!scopeChecks.warehouseActive(doc.warehouseCode())) {
            throw ApiException.badRequest("unknown_warehouse", "Unknown or inactive warehouse.");
        }

        Set<String> requested = doc.lines().stream().map(Line::itemCode).collect(Collectors.toSet());
        // SQL Server compares codes case-insensitively; do the same here.
        Set<String> known = scopeChecks.existingItemCodes(requested).stream()
                .map(c -> c.toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
        List<String> unknown = requested.stream()
                .filter(c -> !known.contains(c.toUpperCase(Locale.ROOT))).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "unknown_items",
                    "Some items do not exist in the ERP.", Map.of("items", unknown));
        }
    }
}
