package az.inci.zdroid.api.sales;

import az.inci.zdroid.api.sales.PricingRepository.ItemPrice;
import az.inci.zdroid.api.sales.SalesDocumentDtos.Line;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Decides on the server whether a van sale stays a SALE or needs approval as SALE_OVER_DISCOUNT.
 * Legacy did this on the device: a line's discount above the price list's maximum discount switched
 * the sale. Here the line's net price (price × (100 − discount) / 100) is compared with the lowest net
 * price the price list allows (list price × (100 − max discount) / 100), so a lowered price with no
 * discount is caught too. Items without a list price for the customer's price code (the legacy
 * catalog never offered those) also need approval.
 */
final class DiscountPolicy {

    /** Device prices have 4 decimals; differences below half of that are rounding. */
    private static final BigDecimal TOLERANCE = new BigDecimal("0.00005");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private DiscountPolicy() {
    }

    /** Item codes of the lines that need approval, in line order, without duplicates. */
    static List<String> overDiscountItems(List<Line> lines, Map<String, ItemPrice> prices) {
        return lines.stream()
                .filter(line -> exceeds(line, prices.get(line.itemCode().toUpperCase(Locale.ROOT))))
                .map(Line::itemCode)
                .distinct()
                .toList();
    }

    private static boolean exceeds(Line line, ItemPrice price) {
        if (price == null || price.listPrice() == null || price.listPrice().signum() <= 0) {
            return true;
        }
        BigDecimal maxDiscount = price.maxDiscount() == null ? BigDecimal.ZERO : price.maxDiscount().max(BigDecimal.ZERO);
        BigDecimal lowestAllowed = net(price.listPrice(), maxDiscount.min(HUNDRED));
        return net(line.price(), line.discount()).compareTo(lowestAllowed.subtract(TOLERANCE)) < 0;
    }

    private static BigDecimal net(BigDecimal price, BigDecimal discountPercent) {
        return price.multiply(HUNDRED.subtract(discountPercent)).divide(HUNDRED, 10, RoundingMode.HALF_UP);
    }
}
