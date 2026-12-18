package az.inci.zdroid.api.transfers;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.IdempotentWriter;
import az.inci.zdroid.api.common.IdempotentWriter.Outcome;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.AmountLimit;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.Line;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.WarehouseTransferRequest;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.WarehouseTransferResult;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserScopeService;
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

/**
 * Transfer requests between the user's own warehouse (PARAM_WHS) and any other active warehouse,
 * as the legacy screen allowed, now enforced on the server. Uses {@link IdempotentWriter}: one
 * transaction, per-user lock, safe retries, ERP errors shown to the user.
 */
@Service
public class WarehouseTransferService {

    static final String OPERATION = "warehouse-transfer";

    private static final Logger log = LoggerFactory.getLogger(WarehouseTransferService.class);

    private final IdempotentWriter writer;
    private final WarehouseTransferRepository repo;
    private final ScopeRepository scopeChecks;
    private final UserScopeService scopes;
    private final ZdroidProperties props;

    public WarehouseTransferService(IdempotentWriter writer, WarehouseTransferRepository repo,
                                    ScopeRepository scopeChecks, UserScopeService scopes, ZdroidProperties props) {
        this.writer = writer;
        this.repo = repo;
        this.scopeChecks = scopeChecks;
        this.scopes = scopes;
        this.props = props;
    }

    public Outcome<WarehouseTransferResult> submit(CurrentUser user, String idempotencyKey,
                                                    WarehouseTransferRequest t) {
        checkDuplicates(t.lines());
        return writer.execute(user, idempotencyKey, OPERATION, t, WarehouseTransferResult.class, () -> {
            checkWarehouses(ownWarehouse(user), t);
            checkItems(t.lines());
            repo.stage(user.userId(), user.deviceId(), t);
            repo.createDocument(user.userId());
            log.info("Warehouse transfer {} -> {} ({} lines) submitted by user {} from device {}",
                    t.fromWarehouse(), t.toWarehouse(), t.lines().size(), user.userId(), user.deviceId());
            return new WarehouseTransferResult(t.fromWarehouse(), t.toWarehouse(), t.lines().size(), "SUBMITTED");
        });
    }

    /** Legacy {@code getWhsAmountInfo}, for the user's own warehouse only. */
    public AmountLimit amountLimit(CurrentUser user) {
        String whs = ownWarehouse(user);
        return repo.findAmountLimit(whs).orElseThrow(() ->
                ApiException.notFound("unknown_warehouse", "Your warehouse was not found in the ERP."));
    }

    private String ownWarehouse(CurrentUser user) {
        String whs = scopes.scopeOf(user).warehouse();
        if (whs == null || whs.isBlank()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "no_warehouse_configured",
                    "No warehouse is set for this user in the ERP (PARAM_WHS).");
        }
        return whs.trim();
    }

    private void checkWarehouses(String own, WarehouseTransferRequest t) {
        boolean fromOwn = own.equalsIgnoreCase(t.fromWarehouse().trim());
        boolean toOwn = own.equalsIgnoreCase(t.toWarehouse().trim());
        if (fromOwn && toOwn) {
            throw ApiException.badRequest("same_warehouse", "Source and target warehouse must differ.");
        }
        if (!fromOwn && !toOwn) {
            throw ApiException.forbidden("warehouse_not_allowed",
                    "A transfer must go from or to your own warehouse (" + own + ").");
        }
        String other = (fromOwn ? t.toWarehouse() : t.fromWarehouse()).trim();
        boolean excluded = props.masterData().excludedWarehouses().stream().anyMatch(other::equalsIgnoreCase);
        if (excluded || !scopeChecks.warehouseActive(other)) {
            throw ApiException.badRequest("unknown_warehouse", "Unknown or inactive warehouse: " + other);
        }
    }

    private static void checkDuplicates(List<Line> lines) {
        Set<String> seen = new HashSet<>();
        List<String> duplicates = lines.stream().map(l -> l.itemCode().toUpperCase(Locale.ROOT))
                .filter(code -> !seen.add(code)).distinct().sorted().toList();
        if (!duplicates.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "duplicate_items",
                    "Each item may appear only once in a transfer.", Map.of("items", duplicates));
        }
    }

    private void checkItems(List<Line> lines) {
        Set<String> requested = lines.stream().map(Line::itemCode).collect(Collectors.toSet());
        Set<String> known = scopeChecks.existingItemCodes(requested).stream()
                .map(code -> code.toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
        List<String> unknown = requested.stream()
                .filter(code -> !known.contains(code.toUpperCase(Locale.ROOT))).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "unknown_items",
                    "Some items do not exist in the ERP.", Map.of("items", unknown));
        }
    }
}
