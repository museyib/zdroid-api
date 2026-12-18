package az.inci.zdroid.api.auth;

import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;

/**
 * Issues and checks signed JWTs. Access tokens are short-lived and accepted by the resource
 * server; refresh tokens are longer-lived, carry the device id, and are only accepted by
 * {@code POST /auth/refresh}.
 *
 * <p>Refresh tokens are stateless for now, so this milestone needs no new tables in the ERP
 * database. Revocation works by deactivating the user in BMS (checked on every refresh). A
 * server-side token store with per-device revocation can be added with the ZDROID schema later.
 */
@Service
public class TokenService {

    public static final String CLAIM_TYPE = "typ";
    public static final String CLAIM_DEVICE = "dev";
    public static final String TYPE_ACCESS = "access";
    public static final String TYPE_REFRESH = "refresh";

    private final JwtEncoder encoder;
    private final JwtDecoder refreshDecoder;
    private final ZdroidProperties.Jwt cfg;
    private final Clock clock;

    public TokenService(JwtEncoder encoder, SecretKey key, ZdroidProperties props, Clock clock) {
        this.encoder = encoder;
        this.cfg = props.jwt();
        this.clock = clock;
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(cfg.issuer()));
        this.refreshDecoder = decoder;
    }

    public TokenPair issue(String userId, String deviceId) {
        Instant now = clock.instant();
        String access = sign(userId, deviceId, TYPE_ACCESS, now, now.plus(cfg.accessTokenTtl()));
        String refresh = sign(userId, deviceId, TYPE_REFRESH, now, now.plus(cfg.refreshTokenTtl()));
        return new TokenPair(access, refresh, "Bearer", cfg.accessTokenTtl().toSeconds());
    }

    /** Validates a refresh token and returns its subject and device; throws 401 otherwise. */
    public RefreshClaims parseRefresh(String token) {
        Jwt jwt;
        try {
            jwt = refreshDecoder.decode(token);
        } catch (JwtException e) {
            throw ApiException.unauthorized("invalid_refresh_token", "Session expired. Please sign in again.");
        }
        if (!TYPE_REFRESH.equals(jwt.getClaimAsString(CLAIM_TYPE))) {
            throw ApiException.unauthorized("invalid_refresh_token", "Session expired. Please sign in again.");
        }
        return new RefreshClaims(jwt.getSubject(), jwt.getClaimAsString(CLAIM_DEVICE));
    }

    private String sign(String userId, String deviceId, String type, Instant issuedAt, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(cfg.issuer())
                .subject(userId)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim(CLAIM_TYPE, type)
                .claim(CLAIM_DEVICE, deviceId)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public record TokenPair(String accessToken, String refreshToken, String tokenType, long expiresIn) {
    }

    public record RefreshClaims(String userId, String deviceId) {
    }
}
