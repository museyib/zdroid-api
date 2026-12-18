package az.inci.zdroid.api.sales;

import static org.assertj.core.api.Assertions.assertThat;

import az.inci.zdroid.api.sales.PricingRepository.ItemPrice;
import az.inci.zdroid.api.sales.SalesDocumentDtos.Line;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiscountPolicyTest {

    private static Line line(String item, String price, String discount) {
        return new Line(item, BigDecimal.ONE, new BigDecimal(price), new BigDecimal(discount), null, null);
    }

    private static Map<String, ItemPrice> listed(String item, String price, String maxDiscount) {
        return Map.of(item.toUpperCase(), new ItemPrice(item, new BigDecimal(price),
                maxDiscount == null ? null : new BigDecimal(maxDiscount), BigDecimal.ONE));
    }

    @Test
    void exactlyTheMaximumDiscountIsAllowed() {
        assertThat(DiscountPolicy.overDiscountItems(List.of(line("A", "10", "15")), listed("A", "10", "15"))).isEmpty();
        assertThat(DiscountPolicy.overDiscountItems(List.of(line("A", "10", "15.01")), listed("A", "10", "15")))
                .containsExactly("A");
    }

    @Test
    void netPriceCountsNotTheDiscountField() {
        // Higher price with a bigger discount, still above the lowest allowed net price (8.50).
        assertThat(DiscountPolicy.overDiscountItems(List.of(line("A", "11", "20")), listed("A", "10", "15"))).isEmpty();
        // Device rounding of a discounted price (4 decimals) is not an overrun.
        assertThat(DiscountPolicy.overDiscountItems(List.of(line("A", "3.3333", "0")), listed("A", "3.33333", "0")))
                .isEmpty();
    }

    @Test
    void noMaximumMeansNoDiscountAndCaseIsIgnored() {
        assertThat(DiscountPolicy.overDiscountItems(List.of(line("a", "10", "0.5")), listed("A", "10", null)))
                .containsExactly("a");
    }

    @Test
    void missingOrZeroListPriceNeedsApproval() {
        assertThat(DiscountPolicy.overDiscountItems(List.of(line("A", "10", "0")), Map.of())).containsExactly("A");
        assertThat(DiscountPolicy.overDiscountItems(List.of(line("A", "10", "0")), listed("A", "0", "10")))
                .containsExactly("A");
    }

    @Test
    void eachItemIsListedOnce() {
        assertThat(DiscountPolicy.overDiscountItems(
                List.of(line("A", "1", "0"), line("B", "10", "0"), line("A", "2", "0")),
                Map.of("A", new ItemPrice("A", new BigDecimal("5"), null, null),
                        "B", new ItemPrice("B", new BigDecimal("10"), null, null))))
                .containsExactly("A");
    }
}
