package az.inci.zdroid.api.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.validation.annotation.Validated;

/**
 * Application settings under the {@code zdroid.*} prefix. Values that were hard-coded in the
 * legacy C# service (app name, excluded warehouses, minimum app version) live here instead.
 */
@Validated
@ConfigurationProperties(prefix = "zdroid")
public record ZdroidProperties(
        @Valid @NotNull Jwt jwt,
        @Valid @NotNull App app,
        @Valid @NotNull MasterData masterData,
        @Valid Images images,
        @Valid Permissions permissions,
        WebReports webReports,
        SalesLevels salesLevels) {

    public ZdroidProperties {
        if (images == null) {
            images = new Images(null);
        }
        if (webReports == null) {
            webReports = new WebReports(null, null, null);
        }
        if (salesLevels == null) {
            salesLevels = new SalesLevels(null, null, null);
        }
        if (permissions == null) {
            permissions = new Permissions(List.of(), List.of());
        }
    }

    public record Permissions(
            /* User ids allowed to approve, edit and cancel sale orders awaiting approval. */
            List<String> orderApprovers,
            /* User ids allowed to set customers' credit limits (legacy menu 516). */
            List<String> creditLimitEditors) {

        public Permissions {
            orderApprovers = orderApprovers == null ? List.of() : List.copyOf(orderApprovers);
            creditLimitEditors = creditLimitEditors == null ? List.of() : List.copyOf(creditLimitEditors);
        }

        public boolean isOrderApprover(String userId) {
            return contains(orderApprovers, userId);
        }

        public boolean isCreditLimitEditor(String userId) {
            return contains(creditLimitEditors, userId);
        }

        private static boolean contains(List<String> ids, String userId) {
            return ids.stream().anyMatch(id -> id.trim().equalsIgnoreCase(userId));
        }
    }

    public record WebReports(
            /* Legacy menu 515 "Müqayisəli artım faizi": a web report opened in the browser, for order approvers. Unset = none. */
            String comparativeGrowth,
            /* The sales ratio report ("Satış əmsal hesabatı"): the page's address. The API reads it and its data files
               and serves each user only the rows of their own sales units. Unset = none. */
            String salesRatio,
            /* How long the API keeps the sales ratio report's data before reading it again. Default 30 minutes. */
            Duration salesRatioCache) {

        public WebReports {
            if (salesRatioCache == null || salesRatioCache.isNegative() || salesRatioCache.isZero()) {
                salesRatioCache = Duration.ofMinutes(30);
            }
        }

        public String comparativeGrowthOrNull() {
            return comparativeGrowth == null || comparativeGrowth.isBlank() ? null : comparativeGrowth.trim();
        }

        public String salesRatioOrNull() {
            return salesRatio == null || salesRatio.isBlank() ? null : salesRatio.trim();
        }
    }

    public record SalesLevels(
            /* The limits, as the sales ratio report's settings page exports them. Default: the copy in the jar. */
            Resource ratios,
            /* Item group to class (Dəftərxana or Porselen), tab-separated. Default: the copy in the jar. */
            Resource itemClasses,
            /* The price list holding the cost the ratio is taken to. Default M03, "Maya dəyəri (0)". */
            String costPriceCode) {

        public SalesLevels {
            ratios = ratios == null ? new ClassPathResource("sales-levels/sales-ratios.json") : ratios;
            itemClasses = itemClasses == null ? new ClassPathResource("sales-levels/item-classes.txt") : itemClasses;
            costPriceCode = costPriceCode == null || costPriceCode.isBlank() ? "M03" : costPriceCode.trim();
        }
    }

    public record Images(
            /* Folder holding item photos named <itemCode>.jpg (the legacy IIS ~/img folder). Unset = no photos. */
            String directory) {
    }

    public record Jwt(
            /* HMAC-SHA256 signing secret; at least 32 bytes. Supply through ZDROID_JWT_SECRET. */
            @NotBlank @Size(min = 32) String secret,
            @NotBlank String issuer,
            @NotNull Duration accessTokenTtl,
            @NotNull Duration refreshTokenTtl) {
    }

    public record App(
            /* APP_NAME used in VERSION_INFO and SP_CREATE_USER_LOGON_DATA. */
            @NotBlank String name,
            /* Requests whose X-App-Version header is below this value get 426. 0 disables the check. */
            int minVersion,
            /* The published APK, served to signed-in devices for in-app updates (legacy IIS ~/app). Blank: none. */
            String apkFile) {
    }

    public record MasterData(
            /* Warehouses hidden from GET /warehouses (legacy hard-coded '07'). */
            @NotNull List<String> excludedWarehouses,
            /* Longest date range accepted by GET /exchange-rates. */
            @NotNull Duration maxExchangeRateRange,
            /* Most warehouses one stock query may ask for. */
            int maxWarehousesPerQuery) {
    }
}
