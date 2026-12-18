package az.inci.zdroid.api.reports;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Reads the sales ratio web report from where it is published: the page itself, and the data files
 * it names next to it. Only plain file names are accepted, so a changed page cannot point the API
 * at another server or path.
 */
@Component
public class SalesRatioSource {

    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}\\.json");

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** The page at {@code pageUrl}, without its #fragment. */
    public String page(String pageUrl) {
        return get(base(pageUrl));
    }

    /** A data file the page names, read from the page's folder. */
    public String file(String pageUrl, String name) {
        if (name == null || !FILE_NAME.matcher(name).matches()) {
            throw new IllegalStateException("Unexpected data file name in the report page: " + name);
        }
        return get(base(pageUrl).resolve(name));
    }

    static boolean validFileName(String name) {
        return name != null && FILE_NAME.matcher(name).matches();
    }

    private static URI base(String pageUrl) {
        URI uri = URI.create(pageUrl.trim());
        try {
            return new URI(uri.getScheme(), uri.getAuthority(), uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath(),
                    uri.getQuery(), null);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("Bad report address: " + pageUrl, e);
        }
    }

    private String get(URI uri) {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(90)).GET().build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("GET " + uri + " -> " + response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw new IllegalStateException("GET " + uri + " failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted reading " + uri, e);
        }
    }
}
