package az.inci.zdroid.api.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CatalogServiceTest {

    @Test
    void spFilterMatchesTheLegacyFormat() {
        // Legacy client sent "N'A',N'B'" and the legacy server removed all spaces.
        assertThat(CatalogService.spFilter("Brand A, BrandB")).isEqualTo("N'BrandA',N'BrandB'");
        assertThat(CatalogService.spFilter("X")).isEqualTo("N'X'");
    }

    @Test
    void spFilterIsNullWhenEmpty() {
        assertThat(CatalogService.spFilter("")).isNull();
        assertThat(CatalogService.spFilter(" , ")).isNull();
        assertThat(CatalogService.spFilter(null)).isNull();
    }

    @Test
    void spFilterDropsValuesThatCouldBreakOutOfTheSpsDynamicSql() {
        assertThat(CatalogService.spFilter("Good,Bad')--")).isEqualTo("N'Good'");
        assertThat(CatalogService.spFilter("x'y")).isNull();
    }
}
