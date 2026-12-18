package az.inci.zdroid.api.config;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.ShallowEtagHeaderFilter;

import java.time.Clock;

@Configuration
public class AppConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * ETags on the large master-data downloads. A client that sends If-None-Match gets
     * 304 Not Modified with no body when nothing changed, saving mobile data. The server still
     * runs the query; this saves transfer, not database work.
     */
    @Bean
    FilterRegistrationBean<ShallowEtagHeaderFilter> masterDataEtags() {
        FilterRegistrationBean<ShallowEtagHeaderFilter> reg = new FilterRegistrationBean<>(new ShallowEtagHeaderFilter());
        reg.addUrlPatterns("/api/v1/catalog", "/api/v1/barcodes", "/api/v1/customers", "/api/v1/open-invoices",
                "/api/v1/stock");
        reg.setName("masterDataEtags");
        return reg;
    }
}
