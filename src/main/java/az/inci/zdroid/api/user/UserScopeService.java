package az.inci.zdroid.api.user;

import az.inci.zdroid.api.auth.CurrentUser;
import org.springframework.stereotype.Service;

@Service
public class UserScopeService {

    private final UserParamsRepository params;

    public UserScopeService(UserParamsRepository params) {
        this.params = params;
    }

    public UserScope scopeOf(CurrentUser user) {
        return UserScope.fromParams(params.findParamValues(user.userId()));
    }
}
