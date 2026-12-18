package az.inci.zdroid.api.user;

import az.inci.zdroid.api.auth.BmsUserRepository;
import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.user.UserParamsRepository.TerminalParam;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.ArrayList;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "User")
@RestController
@RequestMapping("/api/v1/me")
public class MeController {

    private final UserParamsRepository params;
    private final BmsUserRepository users;
    private final ZdroidProperties props;
    private final UserScopeService scopes;

    public MeController(UserParamsRepository params, BmsUserRepository users, ZdroidProperties props,
                        UserScopeService scopes) {
        this.params = params;
        this.users = users;
        this.props = props;
        this.scopes = scopes;
    }

    /**
     * Replaces the legacy {@code config} action: who the caller is, their data scope, and the
     * terminal parameters the app uses for its behaviour (receipt texts, price code and so on).
     */
    @Operation(summary = "Current user, data scope and terminal configuration")
    @GetMapping
    public MeResponse me(@AuthenticationPrincipal Jwt jwt) {
        CurrentUser user = CurrentUser.from(jwt);
        // An access token outlives a user deleted or disabled in the ERP. SP_GET_USER_TERM_PARAMS would
        // then fail on its foreign key (a 500), so say clearly that the session is over instead.
        if (!users.isActiveTerminalUser(user.userId())) {
            throw ApiException.unauthorized("user_inactive", "Your account is no longer active. Please sign in again.");
        }
        List<TerminalParam> terminalParams = params.findTerminalParams(user.userId());
        // The scope is read the way every other endpoint reads it (BMS_USER_TERM_PARAMS directly), so
        // the app is told exactly what the server enforces. The procedure's list only holds parameters
        // that also have a row in BMS_TERM_PARAM_DEF: with that table incomplete, a user's warehouse
        // was missing here while the transfer and count endpoints still used it.
        UserScope scope = scopes.scopeOf(user);
        List<String> permissions = new ArrayList<>();
        if (props.permissions().isOrderApprover(user.userId())) {
            permissions.add(Permission.ORDER_APPROVER);
        }
        if (scope.branchManager()) {
            permissions.add(Permission.BRANCH_MANAGER);
        }
        if (props.permissions().isCreditLimitEditor(user.userId())) {
            permissions.add(Permission.CREDIT_LIMIT_EDITOR);
        }
        return new MeResponse(user.userId(), user.deviceId(), scope, List.copyOf(permissions), terminalParams);
    }

    /**
     * @param permissions what the app may offer this user; the server checks them again on every call.
     *                    Values: {@value Permission#ORDER_APPROVER}, {@value Permission#BRANCH_MANAGER},
     *                    {@value Permission#CREDIT_LIMIT_EDITOR}.
     */
    public record MeResponse(String userId, String deviceId, UserScope scope, List<String> permissions,
                             List<TerminalParam> params) {
    }

    public static final class Permission {
        public static final String ORDER_APPROVER = "order-approver";
        public static final String BRANCH_MANAGER = "branch-manager";
        public static final String CREDIT_LIMIT_EDITOR = "credit-limit-editor";

        private Permission() {
        }
    }
}
