package az.inci.zdroid.api.catalog;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.catalog.CatalogRepository.Barcode;
import az.inci.zdroid.api.catalog.CatalogRepository.StockLine;
import az.inci.zdroid.api.catalog.CatalogRepository.WarehouseStock;
import az.inci.zdroid.api.catalog.CatalogService.Catalog;
import az.inci.zdroid.api.catalog.CatalogService.SyncStatus;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.user.UserScopeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Catalog")
@RestController
@RequestMapping("/api/v1")
public class CatalogController {

    private static final Pattern WAREHOUSE_CODE = Pattern.compile("[A-Za-z0-9_-]{1,20}");
    /** Values are bound as SQL parameters; this only rejects junk. Photo lookups apply a stricter check. */
    private static final Pattern ITEM_CODE = Pattern.compile("[^\\p{Cntrl}]{1,50}");

    private final CatalogService catalog;
    private final CatalogRepository repo;
    private final ItemImageStore images;
    private final UserScopeService scopes;
    private final ZdroidProperties props;

    public CatalogController(CatalogService catalog, CatalogRepository repo, ItemImageStore images,
                             UserScopeService scopes, ZdroidProperties props) {
        this.catalog = catalog;
        this.repo = repo;
        this.images = images;
        this.scopes = scopes;
        this.props = props;
    }

    /**
     * Replaces {@code goodsn}. Answers 409 {@code open_documents} (with a {@code documents} list)
     * when the user's van warehouse still has unfinished documents. Store {@code syncedAt} and pass
     * it to {@code /sync/status}.
     */
    @Operation(summary = "Item catalog with stock and all price lists for the user's warehouse")
    @GetMapping("/catalog")
    public Catalog catalog(@AuthenticationPrincipal Jwt jwt) {
        return catalog.catalogFor(scopes.scopeOf(CurrentUser.from(jwt)));
    }

    /** Replaces {@code checkPriceChanges}. */
    @Operation(summary = "Whether prices or the user's stock changed since the last catalog download")
    @GetMapping("/sync/status")
    public SyncStatus syncStatus(@AuthenticationPrincipal Jwt jwt,
                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime since) {
        return catalog.syncStatus(scopes.scopeOf(CurrentUser.from(jwt)), since);
    }

    @Operation(summary = "All item barcodes")
    @GetMapping("/barcodes")
    public List<Barcode> barcodes() {
        return repo.findAllBarcodes();
    }

    @Operation(summary = "Free stock of all items in the given warehouses")
    @GetMapping("/stock")
    public List<StockLine> stock(@RequestParam("warehouse") List<String> warehouses) {
        return repo.findStock(validWarehouses(warehouses));
    }

    @Operation(summary = "Free stock of one item in the given warehouses")
    @GetMapping("/items/{code}/stock")
    public List<WarehouseStock> itemStock(@PathVariable String code,
                                          @RequestParam("warehouse") List<String> warehouses) {
        return repo.findItemStock(validItemCode(code), validWarehouses(warehouses));
    }

    @Operation(summary = "The numbers of an item's photos in order; 0 is the main one, and numbers can be missing")
    @GetMapping("/items/{code}/images")
    public List<Integer> itemImages(@PathVariable String code) {
        List<Integer> numbers = images.numbers(validItemCode(code));
        if (numbers.isEmpty()) {
            throw noPhoto();
        }
        return numbers;
    }

    @Operation(summary = "Item photo (JPEG): the main one, or the one with the given number")
    @GetMapping(value = "/items/{code}/image", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<Resource> itemImage(@PathVariable String code, @RequestParam(defaultValue = "0") int number) {
        Path file = images.find(validItemCode(code), number).orElseThrow(CatalogController::noPhoto);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate())
                .contentType(MediaType.IMAGE_JPEG)
                .body(new FileSystemResource(file));
    }

    private static ApiException noPhoto() {
        return ApiException.notFound("image_not_found", "This item has no photo.");
    }

    private List<String> validWarehouses(List<String> warehouses) {
        List<String> codes = warehouses.stream().map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (codes.isEmpty()) {
            throw ApiException.badRequest("warehouse_required", "Give at least one 'warehouse'.");
        }
        int max = props.masterData().maxWarehousesPerQuery();
        if (codes.size() > max) {
            throw ApiException.badRequest("too_many_warehouses", "At most " + max + " warehouses per request.");
        }
        if (!codes.stream().allMatch(c -> WAREHOUSE_CODE.matcher(c).matches())) {
            throw ApiException.badRequest("invalid_warehouse", "Invalid warehouse code.");
        }
        return codes;
    }

    private static String validItemCode(String code) {
        if (!ITEM_CODE.matcher(code).matches()) {
            throw ApiException.badRequest("invalid_item_code", "Invalid item code.");
        }
        return code;
    }
}
