package az.inci.zdroid.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ZdroidApiApplication {

    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(ZdroidApiApplication.class);
        // Before the database pool starts: ZDROID_DB_LEGACY_TLS=true for an old SQL Server (TLS 1.0).
        app.addListeners(new az.inci.zdroid.api.common.LegacyTls());
        app.run(args);
    }
}
