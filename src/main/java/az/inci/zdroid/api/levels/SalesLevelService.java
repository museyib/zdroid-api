package az.inci.zdroid.api.levels;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.levels.SalesLevelController.ItemLimits;
import az.inci.zdroid.api.levels.SalesLevelRepository.LevelItem;
import az.inci.zdroid.api.levels.SalesLevelRules.Limits;
import az.inci.zdroid.api.user.UserScopeService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** Gives the device what it needs to tell an item's sales level (Brend, Çeşid, Qeyri Çeşid) at any price. */
@Service
public class SalesLevelService {

    private final SalesLevelRepository repo;
    private final UserScopeService scopes;
    private final SalesLevelRules rules;
    private final String costPriceCode;

    public SalesLevelService(SalesLevelRepository repo, UserScopeService scopes, ZdroidProperties props, JsonMapper json) {
        this.repo = repo;
        this.scopes = scopes;
        this.costPriceCode = props.salesLevels().costPriceCode();
        this.rules = SalesLevelRules.parse(read(props.salesLevels().ratios()), read(props.salesLevels().itemClasses()), json);
    }

    /** One result per code, in the request's order. */
    public List<ItemLimits> limits(CurrentUser user, List<String> itemCodes) {
        if (!scopes.scopeOf(user).hasSalesUnits()) {
            throw ApiException.forbidden("no_sales_units", "This user has no sales units in the ERP.");
        }
        Set<String> codes = itemCodes.stream().map(SalesLevelService::key).collect(Collectors.toSet());
        Map<String, LevelItem> items = repo.findItems(codes, costPriceCode);
        return itemCodes.stream().map(code -> {
            LevelItem item = items.get(key(code));
            Limits l = item == null ? null : rules.limits(item.group(), item.producer(), item.brand());
            return l == null ? new ItemLimits(code, null, null, null, null)
                    : new ItemLimits(code, item.unitCost(), l.low(), l.high(), l.atLow());
        }).toList();
    }

    private static String key(String itemCode) {
        return itemCode.trim().toUpperCase(Locale.ROOT);
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Sales levels: cannot read " + resource, e);
        }
    }
}
