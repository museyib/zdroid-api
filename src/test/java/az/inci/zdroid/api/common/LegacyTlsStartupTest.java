package az.inci.zdroid.api.common;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Security;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

/** The setting is read from a .env file the way the API reads it, before anything else starts. */
class LegacyTlsStartupTest {

    @Configuration
    static class Empty {
    }

    private final String before = Security.getProperty(LegacyTls.PROPERTY);

    @AfterEach
    void restore() {
        Security.setProperty(LegacyTls.PROPERTY, before);
    }

    private List<String> start(Path dir, String env) throws Exception {
        Path file = dir.resolve(".env");
        Files.writeString(file, env);
        SpringApplication app = new SpringApplication(Empty.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        app.addListeners(new LegacyTls());
        try (ConfigurableApplicationContext ignored =
                     app.run("--spring.config.name=legacy-tls-test",   // not application.yml, whose .env is the developer's
                             "--spring.config.import=optional:file:" + file.toAbsolutePath() + "[.properties]")) {
            return Arrays.stream(Security.getProperty(LegacyTls.PROPERTY).split(",")).map(String::trim).toList();
        }
    }

    @Test
    void aDotEnvSettingAllowsTheOldProtocols(@TempDir Path dir) throws Exception {
        List<String> disabled = start(dir, "ZDROID_DB_LEGACY_TLS=true\n");
        assertFalse(disabled.contains("TLSv1"), disabled.toString());
        assertFalse(disabled.contains("TLS_RSA_*"), disabled.toString());
        assertTrue(disabled.contains("SSLv3"), disabled.toString());
    }

    @Test
    void withoutItNothingChanges(@TempDir Path dir) throws Exception {
        List<String> disabled = start(dir, "OTHER=1\n");
        assertTrue(disabled.contains("TLSv1"), disabled.toString());
    }
}
