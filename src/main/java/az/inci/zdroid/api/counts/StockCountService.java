package az.inci.zdroid.api.counts;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.UserStagingLock;
import az.inci.zdroid.api.counts.StockCountDtos.CountStatus;
import az.inci.zdroid.api.counts.StockCountDtos.CountedItem;
import az.inci.zdroid.api.counts.StockCountDtos.StockCount;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountLine;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountResult;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountResultRequest;
import az.inci.zdroid.api.counts.StockCountRepository.CountHeader;
import az.inci.zdroid.api.user.ScopeRepository;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stock counting on a device: take a count assigned in the ERP, count, upload the result.
 *
 * <p>Uploading is a replace (PUT): sending the same result twice leaves the same rows, so it needs
 * no Idempotency-Key. It runs in one transaction under a lock on the count document; the legacy
 * service could leave a half-written result and mixed up several counts uploaded together.
 */
@Service
public class StockCountService {

    private static final Logger log = LoggerFactory.getLogger(StockCountService.class);

    private final StockCountRepository repo;
    private final ScopeRepository scopeChecks;
    private final UserStagingLock lock;

    public StockCountService(StockCountRepository repo, ScopeRepository scopeChecks, UserStagingLock lock) {
        this.repo = repo;
        this.scopeChecks = scopeChecks;
        this.lock = lock;
    }

    public StockCount get(CurrentUser user, String trxNo) {
        CountHeader c = header(user, trxNo);
        List<StockCountLine> lines = repo.findLines(c.trxNo());
        if (c.blind()) {
            // The point of a blind count: the counter must not see what the ERP expects.
            // Legacy sent it and relied on the app to hide it.
            lines = lines.stream()
                    .map(l -> new StockCountLine(l.itemCode(), l.itemName(), l.barcode(), null, l.countedQuantity()))
                    .toList();
        }
        return new StockCount(c.trxNo(), c.date(), c.description(), c.warehouseCode(), c.blind(), c.status(), lines);
    }

    /** Legacy status "wait": the count is taken by this user's device. Repeating it is harmless. */
    @Transactional
    public CountStatus start(CurrentUser user, String trxNo) {
        CountHeader c = header(user, trxNo);
        return switch (c.status()) {
            case IN_PROGRESS -> CountStatus.IN_PROGRESS;
            case NOT_STARTED -> {
                if (repo.changePickStatus(user.userId(), c.trxNo(), "N", "I") == 0) {
                    throw closed(); // changed under us
                }
                log.info("Stock count {} started by user {} on device {}", c.trxNo(), user.userId(), user.deviceId());
                yield CountStatus.IN_PROGRESS;
            }
            case CLOSED -> throw closed();
        };
    }

    /** Legacy status "reverse": give the count back, e.g. after deleting it on the device. */
    @Transactional
    public CountStatus release(CurrentUser user, String trxNo) {
        CountHeader c = header(user, trxNo);
        return switch (c.status()) {
            case NOT_STARTED -> CountStatus.NOT_STARTED;
            case IN_PROGRESS -> {
                if (repo.changePickStatus(user.userId(), c.trxNo(), "I", "N") == 0) {
                    throw closed();
                }
                log.info("Stock count {} released by user {}", c.trxNo(), user.userId());
                yield CountStatus.NOT_STARTED;
            }
            case CLOSED -> throw closed();
        };
    }

    @Transactional
    public StockCountResult submitResult(CurrentUser user, String trxNo, StockCountResultRequest request) {
        List<CountedItem> lines = request.lines();
        Set<String> seen = new HashSet<>();
        List<String> duplicates = lines.stream().map(l -> l.itemCode().toUpperCase(Locale.ROOT))
                .filter(code -> !seen.add(code)).distinct().sorted().toList();
        if (!duplicates.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "duplicate_items",
                    "Each item may appear only once; add up its quantities on the device.", Map.of("items", duplicates));
        }

        lock.lockResource("zdroid:count:" + trxNo);
        CountHeader c = header(user, trxNo);
        if (c.status() == CountStatus.CLOSED) {
            throw closed();
        }

        Set<String> requested = lines.stream().map(CountedItem::itemCode).collect(Collectors.toSet());
        Set<String> known = scopeChecks.existingItemCodes(requested).stream()
                .map(code -> code.toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
        List<String> unknown = requested.stream()
                .filter(code -> !known.contains(code.toUpperCase(Locale.ROOT))).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "unknown_items",
                    "Some items do not exist in the ERP.", Map.of("items", unknown));
        }

        repo.replaceResult(user.userId(), c, lines);
        log.info("Stock count {} result uploaded by user {} from device {}: {} lines",
                c.trxNo(), user.userId(), user.deviceId(), lines.size());
        return new StockCountResult(c.trxNo(), lines.size(), "SUBMITTED");
    }

    private CountHeader header(CurrentUser user, String trxNo) {
        return repo.findHeader(user.userId(), trxNo).orElseThrow(() ->
                ApiException.notFound("stock_count_not_found", "No such stock count is assigned to you."));
    }

    private static ApiException closed() {
        return ApiException.conflict("stock_count_closed",
                "This stock count is no longer open for counting in the ERP.", Map.of());
    }
}
