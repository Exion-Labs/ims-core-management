package com.ims.identity.api;

import com.ims.identity.application.AuthenticationService;
import com.ims.identity.spi.TenantProvisioningPort;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import com.ims.common.idempotency.IdempotencyExempt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
@IdempotencyExempt(reason = "Authentication flows are unauthenticated or token-rotating; replaying them would be wrong")
public class AuthController {

    public record TenantOnboardingDto(
            @NotBlank @Size(max = 200) String tenantName,
            @NotBlank @Size(min = 2, max = 80) String tenantSlug,
            @NotBlank @Email @Size(max = 255) String adminEmail,
            @NotBlank @Size(max = 200) String adminFullName,
            @NotBlank @Size(min = 8, max = 72) String adminPassword,
            @Size(min = 3, max = 3) String baseCurrency,
            @Size(max = 64) String timezone
    ) {}

    public record CredentialsDto(@NotBlank @Email @Size(max = 255) String email, @NotBlank @Size(max = 72) String password) {}
    public record TokenRotationDto(@NotBlank String refreshToken) {}
    public record InviteCompletionDto(@NotBlank @Size(max = 128) String inviteToken, @NotBlank @Size(max = 200) String fullName, @NotBlank @Size(min = 8, max = 72) String password) {}
    public record RecoveryInitDto(@NotBlank @Email @Size(max = 255) String email) {}
    public record RecoveryFinishDto(@NotBlank String resetToken, @NotBlank @Size(min = 8, max = 72) String newPassword) {}

    private final TenantProvisioningPort tenantProvisioningPort;
    private final AuthenticationService authenticationService;

    public AuthController(
            TenantProvisioningPort tenantProvisioningPort,
            AuthenticationService authenticationService
    ) {
        this.tenantProvisioningPort = tenantProvisioningPort;
        this.authenticationService = authenticationService;
    }

    @PostMapping("/register-tenant")
    @ResponseStatus(HttpStatus.CREATED)
    public TenantProvisioningPort.AuthTokensResponse onboard(@Valid @RequestBody TenantOnboardingDto body) {
        return tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                body.tenantName(), body.tenantSlug(), body.adminEmail(),
                body.adminFullName(), body.adminPassword(), body.baseCurrency(), body.timezone(), "TRIAL"
        ), false);
    }

    @PostMapping("/login")
    public TenantProvisioningPort.AuthTokensResponse signIn(@Valid @RequestBody CredentialsDto body) {
        return authenticationService.login(body.email(), body.password());
    }

    @PostMapping("/refresh")
    public TenantProvisioningPort.AuthTokensResponse rotate(@Valid @RequestBody TokenRotationDto body) {
        return authenticationService.refresh(body.refreshToken());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void signOut(@RequestBody(required = false) TokenRotationDto body) {
        if (body != null) {
            authenticationService.logout(body.refreshToken());
        }
    }

    @PostMapping("/accept-invite")
    public TenantProvisioningPort.AuthTokensResponse completeInvite(@Valid @RequestBody InviteCompletionDto body) {
        return authenticationService.acceptInvite(body.inviteToken(), body.fullName(), body.password());
    }

    @PostMapping("/forgot-password")
    public Map<String, String> initRecovery(@Valid @RequestBody RecoveryInitDto body) {
        authenticationService.requestPasswordReset(body.email());
        return Map.of("status", "RECOVERY_DISPATCHED");
    }

    @PostMapping("/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void finishRecovery(@Valid @RequestBody RecoveryFinishDto body) {
        authenticationService.resetPassword(body.resetToken(), body.newPassword());
    }
}
