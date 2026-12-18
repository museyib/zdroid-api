package az.inci.zdroid.api.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record LoginRequest(
            @NotBlank @Size(max = 50) String userId,
            @NotBlank @Size(max = 100) String password,
            /* Stable device identifier (Android ANDROID_ID). */
            @NotBlank @Size(max = 64) String deviceId,
            /* "Phone" or "Tablet", as the legacy app reported. */
            @Size(max = 20) String deviceType,
            @PositiveOrZero int appVersion) {
    }

    public record RefreshRequest(@NotBlank String refreshToken) {
    }
}
