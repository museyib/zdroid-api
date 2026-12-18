package az.inci.zdroid.api.catalog;

import az.inci.zdroid.api.catalog.CatalogRepository.BlockingDocument;
import az.inci.zdroid.api.catalog.CatalogRepository.CatalogRow;
import az.inci.zdroid.api.catalog.CatalogRepository.CatalogRows;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.user.UserScope;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class CatalogService {

    private static final Logger log = LoggerFactory.getLogger(CatalogService.class);

    private final CatalogRepository repo;
    private final ItemImageStore images;

    public CatalogService(CatalogRepository repo, ItemImageStore images) {
        this.repo = repo;
        this.images = images;
    }

    /**
     * Full item catalog for the user's warehouse, with stock and every price list. Mirrors the
     * legacy {@code goodsn} action, with all inputs taken from the user's ERP settings.
     */
    public Catalog catalogFor(UserScope scope) {
        String whs = scope.catalogWarehouse();
        if (whs.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_warehouse_configured",
                    "No warehouse is set up for this user in the ERP (PARAM_WHS / PARAM_OWHS).");
        }

        // Legacy rule: a van warehouse (one that is not the user's order warehouse) may only
        // reload its catalog when it has no unfinished documents.
        if (!whs.equals(scope.orderWarehouse().trim())) {
            List<BlockingDocument> blocking = repo.findDocumentsBlockingCatalog(whs);
            if (!blocking.isEmpty()) {
                throw ApiException.conflict("open_documents",
                        "Finish or close the listed documents before reloading goods.",
                        Map.of("documents", blocking));
            }
        }

        // Taken before the read, so a change made while the catalog is being built is still
        // reported by the next /sync/status call.
        LocalDateTime syncedAt = repo.databaseNow();
        CatalogRows data = repo.loadCatalog(scope.salesUnitList(), scope.company(), whs,
                spFilter(scope.itemClasses()), spFilter(scope.brands()));

        Set<String> withImage = images.codesWithImage();
        List<CatalogItem> items = new ArrayList<>(data.rows().size());
        for (CatalogRow row : data.rows()) {
            List<ItemPrice> prices = new ArrayList<>(data.priceCodes().size());
            for (int k = 0; k < data.priceCodes().size(); k++) {
                prices.add(new ItemPrice(data.priceCodes().get(k), row.prices().get(k), row.discounts().get(k)));
            }
            items.add(new CatalogItem(row.code(), row.barcode(), row.name(), row.brand(), row.quantity(),
                    row.notes(), ItemImageStore.hasImage(withImage, row.code()), prices));
        }
        return new Catalog(whs, syncedAt, data.priceCodes(), items);
    }

    /** Legacy {@code checkPriceChanges}, against a server-issued watermark. */
    public SyncStatus syncStatus(UserScope scope, LocalDateTime since) {
        boolean prices = repo.pricesChangedSince(since);
        String whs = scope.warehouse().trim();
        boolean stock = !whs.isEmpty() && repo.stockAdjustedSince(whs, since);
        return new SyncStatus(prices, stock, prices || stock);
    }

    /**
     * Builds the class/brand argument for SP_TRANSFORM_PRICE_LIST_ALL in the format the SP has
     * always received from the legacy stack: {@code N'A',N'B'}, with spaces removed. The SP is
     * expected to splice this into dynamic SQL, so any item containing a quote is dropped.
     * Returns null for "no filter".
     */
    static String spFilter(String commaSeparated) {
        List<String> items = new ArrayList<>();
        for (String raw : UserScope.splitList(commaSeparated)) {
            String item = raw.replace(" ", "");
            if (item.isEmpty()) {
                continue;
            }
            if (item.indexOf('\'') >= 0) {
                log.warn("Ignoring catalog filter value with a quote: {}", item);
                continue;
            }
            items.add(item);
        }
        return items.isEmpty() ? null : items.stream().map(s -> "N'" + s + "'").collect(Collectors.joining(","));
    }

    public record Catalog(String warehouse, LocalDateTime syncedAt, List<String> priceCodes, List<CatalogItem> items) {
    }

    public record CatalogItem(String code, String barcode, String name, String brand, BigDecimal quantity,
                              String notes, boolean hasImage, List<ItemPrice> prices) {
    }

    public record ItemPrice(String priceCode, BigDecimal price, BigDecimal discount) {
    }

    /** Keep using the {@code syncedAt} of the last catalog download as {@code since} until the next reload. */
    public record SyncStatus(boolean pricesChanged, boolean stockAdjusted, boolean reloadRequired) {
    }
}
