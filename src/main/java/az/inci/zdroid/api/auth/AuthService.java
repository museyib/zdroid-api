package az.inci.zdroid.api.auth;

import az.inci.zdroid.api.auth.AuthDtos.LoginRequest;
import az.inci.zdroid.api.auth.AuthDtos.RefreshRequest;
import az.inci.zdroid.api.auth.TokenService.RefreshClaims;
import az.inci.zdroid.api.auth.TokenService.TokenPair;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final BmsUserRepository users;
    private final TokenService tokens;
    private final ZdroidProperties props;

    public AuthService(BmsUserRepository users, TokenService tokens, ZdroidProperties props) {
        this.users = users;
        this.tokens = tokens;
        this.props = props;
    }

    public TokenPair login(LoginRequest req) {
        if (!users.credentialsValid(req.userId(), req.password())) {
            log.info("Login failed for user {} from device {}", req.userId(), req.deviceId());
            // Same message whether the user is unknown, inactive or the password is wrong.
            throw ApiException.unauthorized("invalid_credentials", "Invalid username or password.");
        }
        users.recordLogon(req.userId(), req.deviceId(), req.deviceType(), String.valueOf(req.appVersion()),
                props.app().name());
        log.info("Login ok for user {} from device {}", req.userId(), req.deviceId());
        return tokens.issue(req.userId(), req.deviceId());
    }

    public TokenPair refresh(RefreshRequest req) {
        RefreshClaims claims = tokens.parseRefresh(req.refreshToken());
        if (!users.isActiveTerminalUser(claims.userId())) {
            throw ApiException.unauthorized("user_inactive", "This user can no longer sign in.");
        }
        return tokens.issue(claims.userId(), claims.deviceId());
    }
}
