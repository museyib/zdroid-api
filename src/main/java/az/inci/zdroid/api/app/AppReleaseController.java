package az.inci.zdroid.api.app;

import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Replaces the legacy {@code getAppVersion} action. Exempt from the minimum-version check so an
 * outdated client can still discover that an update exists.
 */
@Tag(name = "App")
@RestController
@RequestMapping("/api/v1/app")
public class AppReleaseController {

    private final JdbcClient jdbc;
    private final ZdroidProperties props;

    public AppReleaseController(JdbcClient jdbc, ZdroidProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    @Operation(summary = "Latest published app version")
    @GetMapping("/releases/latest")
    public AppRelease latest() {
        String version = jdbc.sql("SELECT TOP 1 APP_VERSION FROM VERSION_INFO WHERE APP_NAME = :app")
                .param("app", props.app().name())
                .query(String.class)
                .optional()
                .orElseThrow(() -> ApiException.notFound("release_not_found", "No release is published."));
        try {
            return new AppRelease(Integer.parseInt(version.trim()), apk().isPresent());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("VERSION_INFO.APP_VERSION is not a number: " + version, e);
        }
    }

    /**
     * Legacy downloaded {@code ZDroid.apk} from the service's web folder without signing in; here only signed-in
     * devices get it. The app checks the package name and version of what it downloaded before installing.
     */
    @Operation(summary = "The APK of the latest release")
    @GetMapping("/releases/latest/apk")
    public ResponseEntity<FileSystemResource> apkFile() {
        Path file = apk().orElseThrow(() -> ApiException.notFound("apk_not_found", "No APK is published."));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.android.package-archive"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("ZDroid.apk").build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new FileSystemResource(file));
    }

    private Optional<Path> apk() {
        String f = props.app().apkFile();
        if (f == null || f.isBlank()) {
            return Optional.empty();
        }
        Path p = Path.of(f.trim());
        return Files.isRegularFile(p) ? Optional.of(p) : Optional.empty();
    }

    /** @param downloadable an APK is published, so the app can update itself */
    public record AppRelease(int versionCode, boolean downloadable) {
    }
}
