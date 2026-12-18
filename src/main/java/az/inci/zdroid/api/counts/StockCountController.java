package az.inci.zdroid.api.counts;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.counts.StockCountDtos.CountStatus;
import az.inci.zdroid.api.counts.StockCountDtos.StockCount;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountResult;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountResultRequest;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Stock counts")
@RestController
@RequestMapping("/api/v1/stock-counts")
public class StockCountController {

    private static final long MAX_RANGE_DAYS = 366;
    private static final int MAX_PAGE_SIZE = 1000;

    private final StockCountService service;
    private final StockCountRepository repo;

    public StockCountController(StockCountService service, StockCountRepository repo) {
        this.service = service;
        this.repo = repo;
    }

    /** Replaces {@code getInventorizations}. Blind and normal counts together; see {@code blind}. */
    @Operation(summary = "Stock counts assigned to me that are not started or in progress")
    @GetMapping
    public List<StockCountSummary> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "100") int size) {
        if (to.isBefore(from)) {
            throw ApiException.badRequest("invalid_date_range", "'to' must not be before 'from'.");
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            throw ApiException.badRequest("date_range_too_long", "Date range may be at most " + MAX_RANGE_DAYS + " days.");
        }
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw ApiException.badRequest("invalid_page", "page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        if (search != null && search.length() > 100) {
            throw ApiException.badRequest("search_too_long", "Search text may be at most 100 characters.");
        }
        return repo.findAssigned(CurrentUser.from(jwt).userId(), from, to, search, page * size, size);
    }

    /** Replaces {@code getInventorization}. For a blind count the expected quantities are left out. */
    @Operation(summary = "One stock count with its lines")
    @GetMapping("/{trxNo}")
    public StockCount get(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return service.get(CurrentUser.from(jwt), trxNo);
    }

    /** Replaces {@code fiziki_inventarlasma_change_status} with status "wait". */
    @Operation(summary = "Take the count on this device (marks it in progress in the ERP)")
    @PostMapping("/{trxNo}/start")
    public Map<String, CountStatus> start(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return Map.of("status", service.start(CurrentUser.from(jwt), trxNo));
    }

    /** Replaces {@code fiziki_inventarlasma_change_status} with status "reverse". */
    @Operation(summary = "Give the count back (marks it not started in the ERP)")
    @PostMapping("/{trxNo}/release")
    public Map<String, CountStatus> release(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo) {
        return Map.of("status", service.release(CurrentUser.from(jwt), trxNo));
    }

    /** Replaces {@code uploadInventorizations}, one count per request. Safe to repeat. */
    @Operation(summary = "Upload the counted quantities (replaces an earlier upload of this count)")
    @PutMapping("/{trxNo}/result")
    public StockCountResult submitResult(@AuthenticationPrincipal Jwt jwt, @PathVariable String trxNo,
                                         @Valid @RequestBody StockCountResultRequest request) {
        return service.submitResult(CurrentUser.from(jwt), trxNo, request);
    }
}
