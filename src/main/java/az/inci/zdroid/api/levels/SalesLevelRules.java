package az.inci.zdroid.api.levels;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The sales ratio report's rules ("Satış əmsal hesabatı"): the ratio of the sale amount with VAT to its cost puts a
 * sale into Brend, Çeşid or Qeyri Çeşid. The limits depend on the item's class, Dəftərxana or Porselen, which is not
 * in the ERP: it is assigned to the ERP's item groups (INV_GROUP) by a file. Items of the "Alınma" producers have
 * their own single limit, whatever their class.
 */
public final class SalesLevelRules {

    public enum Level {
        /** Brend */
        BRAND,
        /** Çeşid */
        ASSORTMENT,
        /** Qeyri Çeşid */
        NON_ASSORTMENT
    }

    public enum ItemClass { OFFICE, PORCELAIN }

    /**
     * @param high  null: never BRAND (Alınma)
     * @param atLow the level exactly at {@code low}; null when the ratios file does not say (Alınma)
     */
    public record Limits(BigDecimal low, BigDecimal high, Level atLow) {
    }

    private static final Set<String> PURCHASE_PRODUCERS = Set.of("ALINMA", "ALINMA (TECHIZAT)", "ALINMA (YEMEKXANA)");
    private static final Set<String> EXCLUDED_BRANDS = Set.of("QARDASHLAR", "QARDASLAR");
    /** How the class file names the items without a group. */
    private static final String BLANK_GROUP = "(BLANK)";

    private final Map<ItemClass, Limits> ranges;
    private final Limits purchase;
    private final Map<String, ItemClass> classes;

    private SalesLevelRules(Map<ItemClass, Limits> ranges, Limits purchase, Map<String, ItemClass> classes) {
        this.ranges = ranges;
        this.purchase = purchase;
        this.classes = classes;
    }

    /**
     * @param ratiosJson  the file the report's settings page exports ("inci-sales-ratios")
     * @param classesText "Qrup[tab]Sinif" lines with a heading
     * @throws IllegalStateException if either is not usable: a wrong level is worse than an API that does not start
     */
    static SalesLevelRules parse(String ratiosJson, String classesText, JsonMapper json) {
        JsonNode config = json.readTree(ratiosJson).path("config");
        Map<ItemClass, Limits> ranges = Map.of(
                ItemClass.OFFICE, range(config, "office"),
                ItemClass.PORCELAIN, range(config, "porcelain"));
        JsonNode equal = config.path("purchase").path("equal");
        Level purchaseEqual = null;
        if (!equal.isNull() && !equal.isMissingNode()) {
            purchaseEqual = switch (equal.asString("")) {
                case "assortment" -> Level.ASSORTMENT;
                case "nonAssortment" -> Level.NON_ASSORTMENT;
                default -> throw new IllegalStateException("Sales ratios: unknown purchase.equal " + equal);
            };
        }
        return new SalesLevelRules(ranges, new Limits(positive(config, "purchase", "cut"), null, purchaseEqual), classes(classesText));
    }

    private static Limits range(JsonNode config, String kind) {
        Limits r = new Limits(positive(config, kind, "low"), positive(config, kind, "high"), Level.ASSORTMENT);
        if (r.low().compareTo(r.high()) > 0) {
            throw new IllegalStateException("Sales ratios: " + kind + ".low is above " + kind + ".high");
        }
        return r;
    }

    private static BigDecimal positive(JsonNode config, String kind, String field) {
        JsonNode v = config.path(kind).path(field);
        if (!v.isNumber() || v.decimalValue().signum() <= 0) {
            throw new IllegalStateException("Sales ratios: " + kind + "." + field + " is not a positive number");
        }
        return v.decimalValue();
    }

    private static Map<String, ItemClass> classes(String text) {
        Map<String, ItemClass> result = new HashMap<>();
        text.replace("\uFEFF", "").lines().skip(1).filter(l -> !l.isBlank()).forEach(line -> {
            String[] cells = line.split("\t");
            ItemClass c = cells.length != 2 ? null : switch (norm(cells[1])) {
                case "DEFTERXANA" -> ItemClass.OFFICE;
                case "PORSELEN" -> ItemClass.PORCELAIN;
                default -> null;
            };
            if (c == null) {
                throw new IllegalStateException("Item classes: cannot read the line '" + line + "'");
            }
            ItemClass other = result.put(norm(cells[0]), c);
            if (other != null && other != c) {
                throw new IllegalStateException("Item classes: '" + cells[0] + "' has two classes");
            }
        });
        if (result.isEmpty()) {
            throw new IllegalStateException("Item classes: the file has no groups");
        }
        return result;
    }

    /** The limits an item goes by; null when it has no level: the report leaves the QARDAŞLAR brand out. */
    Limits limits(String group, String producer, String brand) {
        if (EXCLUDED_BRANDS.contains(norm(brand))) {
            return null;
        }
        String g = norm(group);
        ItemClass itemClass = classes.get(g.isEmpty() ? BLANK_GROUP : g);
        // Groups missing from the class file go by the Alınma limit too (decided 2026-12-22; they are not in use).
        return itemClass == null || PURCHASE_PRODUCERS.contains(norm(producer)) ? purchase : ranges.get(itemClass);
    }

    /** The report's own way of comparing names: no case, no Azerbaijani letters, single spaces. */
    static String norm(String s) {
        if (s == null) {
            return "";
        }
        String upper = s.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        StringBuilder b = new StringBuilder(upper.length());
        for (char c : upper.toCharArray()) {
            int at = "İƏŞÇĞÖÜ".indexOf(c);
            b.append(at < 0 ? c : "IESCGOU".charAt(at));
        }
        return b.toString();
    }
}
