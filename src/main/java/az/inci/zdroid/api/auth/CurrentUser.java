package az.inci.zdroid.api.auth;

import org.springframework.security.oauth2.jwt.Jwt;

/** The authenticated caller, taken from the access token. Never from request parameters. */
public record CurrentUser(String userId, String deviceId) {

    public static CurrentUser from(Jwt jwt) {
        return new CurrentUser(jwt.getSubject(), jwt.getClaimAsString(TokenService.CLAIM_DEVICE));
    }
}
