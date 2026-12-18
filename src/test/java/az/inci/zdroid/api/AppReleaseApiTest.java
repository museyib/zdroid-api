package az.inci.zdroid.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** The APK download for in-app updates. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class AppReleaseApiTest {

    static final Path APK;

    static {
        try {
            APK = Files.createTempFile("zdroid", ".apk");
            Files.write(APK, new byte[]{'P', 'K', 3, 4});
            APK.toFile().deleteOnExit();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("zdroid.app.apk-file", APK::toString);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @Test
    void signedInDevicesDownloadThePublishedApk() throws Exception {
        mvc.perform(get("/api/v1/app/releases/latest/apk").header("Authorization", "Bearer " + tokens.issue("U1", "dev-1").accessToken()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/vnd.android.package-archive"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"ZDroid.apk\""))
                .andExpect(content().bytes(new byte[]{'P', 'K', 3, 4}));
    }

    @Test
    void noOneElseDoes() throws Exception {
        mvc.perform(get("/api/v1/app/releases/latest/apk")).andExpect(status().isUnauthorized());
    }
}