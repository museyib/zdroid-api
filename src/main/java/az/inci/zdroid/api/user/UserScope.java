package az.inci.zdroid.api.user;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * What data a user may see and act on, derived on the server from BMS_USER_TERM_PARAMS. The legacy
 * service trusted company, sales unit (SBE) and warehouse values sent by the client; endpoints in
 * this API must take them from here instead.
 *
 * @param company        PARAM_COMPANY (CC)
 * @param branch         PARAM_BRANCH
 * @param salesUnitList  PARAM_MANAGER as stored: comma-separated SBE codes, the root(s) of the user's hierarchy
 * @param warehouse      PARAM_WHS, the user's own (van) warehouse
 * @param orderWarehouse PARAM_OWHS, the warehouse orders are taken from
 * @param itemClasses    PARAM_ARTICUL: comma-separated item classes the catalog is limited to (empty = all)
 * @param brands         PARAM_BRANDS: comma-separated brands the catalog is limited to (empty = all)
 * @param branchManager  PARAM_BRANCH_MANAGER = "1": may cancel open sale requests and turn them into orders
 * @param warehouseList  PARAM_WHS_LIST: comma-separated further warehouses the user works with
 * @param priceCode      PARAM_PRICE_CODE: the store's shelf price list (price check)
 */
public record UserScope(
        String company,
        String branch,
        String salesUnitList,
        String warehouse,
        String orderWarehouse,
        String itemClasses,
        String brands,
        boolean branchManager,
        String warehouseList,
        String priceCode) {

    public static UserScope fromParams(Map<String, String> params) {
        return new UserScope(
                params.getOrDefault("PARAM_COMPANY", ""),
                params.getOrDefault("PARAM_BRANCH", ""),
                params.getOrDefault("PARAM_MANAGER", ""),
                params.getOrDefault("PARAM_WHS", ""),
                params.getOrDefault("PARAM_OWHS", ""),
                params.getOrDefault("PARAM_ARTICUL", ""),
                params.getOrDefault("PARAM_BRANDS", ""),
                "1".equals(params.getOrDefault("PARAM_BRANCH_MANAGER", "").trim()),
                params.getOrDefault("PARAM_WHS_LIST", ""),
                params.getOrDefault("PARAM_PRICE_CODE", ""));
    }

    /** Own warehouse, order warehouse and PARAM_WHS_LIST, upper case, without blanks or duplicates. */
    public List<String> warehouses() {
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(warehouse, orderWarehouse),
                        splitList(warehouseList).stream())
                .map(w -> w == null ? "" : w.trim().toUpperCase(java.util.Locale.ROOT))
                .filter(w -> !w.isEmpty())
                .distinct()
                .toList();
    }

    public List<String> salesUnits() {
        return splitList(salesUnitList);
    }

    public boolean hasSalesUnits() {
        return !salesUnits().isEmpty();
    }

    /**
     * Warehouse whose stock and prices the catalog is built for. Same rule as the legacy client:
     * the user's own (van) warehouse, falling back to the order warehouse.
     */
    public String catalogWarehouse() {
        return warehouse.isBlank() ? orderWarehouse.trim() : warehouse.trim();
    }

    /**
     * The user works from a warehouse of their own (van or branch), not straight from the order
     * warehouse: legacy {@code isHotSale()}, which unlocked the transfer copy buttons in the app.
     */
    public boolean hasOwnWarehouse() {
        return !warehouse.isBlank() && !warehouse.trim().equalsIgnoreCase(orderWarehouse.trim());
    }

    public static List<String> splitList(String value) {
        if (value == null) {
            return List.of();
        }
        return Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
}
