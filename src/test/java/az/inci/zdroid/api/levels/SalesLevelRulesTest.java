package az.inci.zdroid.api.levels;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import az.inci.zdroid.api.levels.SalesLevelRules.Level;
import az.inci.zdroid.api.levels.SalesLevelRules.Limits;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/** The rules with the files shipped in the jar. */
class SalesLevelRulesTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String RATIOS = file("sales-ratios.json");
    static final String CLASSES = file("item-classes.txt");
    static final Limits OFFICE = limits("1.35", "1.55");
    static final Limits PORCELAIN = limits("1.2", "1.4");
    static final Limits PURCHASE = limits("1.3", null);

    final SalesLevelRules rules = SalesLevelRules.parse(RATIOS, CLASSES, JSON);

    static String file(String name) {
        try {
            return new ClassPathResource("sales-levels/" + name).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Limits limits(String low, String high) {
        return new Limits(new BigDecimal(low), high == null ? null : new BigDecimal(high), Level.ASSORTMENT);
    }

    @Test
    void theGroupsClassDecides() {
        assertThat(rules.limits("Dəftərlər", "INCI", "OYAL")).isEqualTo(OFFICE);
        assertThat(rules.limits("Boşqablar", "INCI", "OYAL")).isEqualTo(PORCELAIN);
        assertThat(rules.limits("  KİTAB   AKSESUARLARI ", null, null)).isEqualTo(OFFICE);
        assertThat(rules.limits(null, null, null)).as("(blank) in the file").isEqualTo(OFFICE);
    }

    @ParameterizedTest
    @CsvSource({"Alınma, Dəftərlər", "alınma (təchizat), Boşqablar", "ALINMA (YEMƏKXANA), Pizzalar"})
    void alinmaHasItsOwnLimitWhateverTheGroup(String producer, String group) {
        assertThat(rules.limits(group, producer, null)).isEqualTo(PURCHASE);
    }

    @Test
    void otherAlinmaProducersGoByTheirGroup() {
        assertThat(rules.limits("Dəftərlər", "Alınma (Qaraj)", null)).isEqualTo(OFFICE);
    }

    @Test
    void groupsWithoutAClassGoByTheAlinmaLimit() {
        assertThat(rules.limits("Pizzalar", "INCI", null)).isEqualTo(PURCHASE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"QARDAŞLAR", "Qardashlar"})
    void theExcludedBrandHasNoLevel(String brand) {
        assertThat(rules.limits("Dəftərlər", "Alınma", brand)).isNull();
    }

    @Test
    void theRatiosFileDecidesAlinmaAtTheLimit() {
        assertThat(alinmaAtTheLimit("\"nonAssortment\"")).isEqualTo(Level.NON_ASSORTMENT);
        assertThat(alinmaAtTheLimit("null")).isNull();
    }

    private static Level alinmaAtTheLimit(String equal) {
        return SalesLevelRules.parse(RATIOS.replace("\"assortment\"", equal), CLASSES, JSON)
                .limits("Dəftərlər", "Alınma", null).atLow();
    }

    @Test
    void unusableFilesAreRefused() {
        assertThatThrownBy(() -> SalesLevelRules.parse("{}", CLASSES, JSON)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SalesLevelRules.parse(RATIOS.replace("1.35", "1.6"), CLASSES, JSON))
                .hasMessageContaining("office.low");
        assertThatThrownBy(() -> SalesLevelRules.parse(RATIOS, "Qrup\tSinif\nX\tBaşqa\n", JSON)).hasMessageContaining("Başqa");
        assertThatThrownBy(() -> SalesLevelRules.parse(RATIOS, "Qrup\tSinif\n", JSON)).isInstanceOf(IllegalStateException.class);
    }
}
