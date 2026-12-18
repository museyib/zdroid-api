package az.inci.zdroid.api.common;

import az.inci.zdroid.api.config.ZdroidProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Replaces the legacy "password suffix must equal TOKEN" trick. Clients send their build number in
 * {@code X-App-Version}; anything below {@code zdroid.app.min-version} gets 426 Upgrade Required.
 * The release-info endpoint stays reachable so an outdated client can still find the update.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AppVersionFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-App-Version";

    private final ZdroidProperties props;

    public AppVersionFilter(ZdroidProperties props) {
        this.props = props;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return props.app().minVersion() <= 0
                || !path.startsWith("/api/")
                || path.startsWith("/api/v1/app/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        int version = parse(request.getHeader(HEADER));
        if (version < props.app().minVersion()) {
            response.setStatus(HttpStatus.UPGRADE_REQUIRED.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write("""
                    {"type":"about:blank","title":"Upgrade Required","status":426,\
                    "detail":"This app version is no longer supported. Please update.","code":"app_upgrade_required"}""");
            return;
        }
        chain.doFilter(request, response);
    }

    private static int parse(String header) {
        if (header == null) {
            return -1;
        }
        try {
            return Integer.parseInt(header.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
