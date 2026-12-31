package com.ims.identity.application;

import com.ims.common.email.EmailComposer;
import com.ims.common.email.EmailMessage;
import com.ims.common.email.EmailTemplate;
import com.ims.common.email.MailProperties;
import com.ims.config.security.JwtTokenService;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.UserAccount;
import com.ims.identity.infrastructure.persistence.TenantRepository;
import com.ims.identity.infrastructure.persistence.UserAccountRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Renders account emails. Tokens are created here, at sending time, and only their hash is stored.
 */
@Component
public class IdentityEmailComposer implements EmailComposer {

    static final Duration INVITE_TTL = Duration.ofDays(7);
    static final Duration RESET_TTL = Duration.ofHours(1);

    private final UserAccountRepository userAccountRepository;
    private final TenantRepository tenantRepository;
    private final MailProperties mailProperties;

    public IdentityEmailComposer(
            UserAccountRepository userAccountRepository,
            TenantRepository tenantRepository,
            MailProperties mailProperties
    ) {
        this.userAccountRepository = userAccountRepository;
        this.tenantRepository = tenantRepository;
        this.mailProperties = mailProperties;
    }

    @Override
    public boolean supports(EmailTemplate template) {
        return switch (template) {
            case USER_INVITE, PASSWORD_RESET, PASSWORD_CHANGED -> true;
        };
    }

    @Override
    public Optional<EmailMessage> compose(EmailTemplate template, UUID tenantId, UUID userId) {
        if (mailProperties.portalBaseUrl().isEmpty()) {
            throw new IllegalStateException("IMS_PORTAL_BASE_URL is not configured, so email links cannot be built");
        }
        UserAccount user = userAccountRepository.findByTenantIdAndId(tenantId, userId).orElse(null);
        Tenant tenant = tenantRepository.findById(tenantId).orElse(null);
        if (user == null || tenant == null || !Tenant.Status.ACTIVE.name().equals(tenant.getStatus())) {
            return Optional.empty();
        }
        UserAccount.Status required = template == EmailTemplate.USER_INVITE
                ? UserAccount.Status.INVITED
                : UserAccount.Status.ACTIVE;
        if (!required.name().equals(user.getStatus())) {
            return Optional.empty();
        }
        return Optional.of(switch (template) {
            case USER_INVITE -> invite(user, tenant);
            case PASSWORD_RESET -> passwordReset(user);
            case PASSWORD_CHANGED -> passwordChanged(user);
        });
    }

    private EmailMessage invite(UserAccount user, Tenant tenant) {
        String token = JwtTokenService.generateRandomToken(32);
        user.setInviteTokenHash(JwtTokenService.sha256Hex(token));
        user.setInviteExpiresAt(Instant.now().plus(INVITE_TTL));
        userAccountRepository.save(user);
        String product = mailProperties.fromName();
        return render(
                user,
                "You have been invited to join " + tenant.getName() + " on " + product,
                "You have been invited to join " + tenant.getName() + " on " + product
                        + ". Select the button below to set your password and activate your account.",
                "Accept invitation",
                mailProperties.portalBaseUrl() + "/accept-invite?token=" + token,
                "This link expires in 7 days and can be used once. If you were not expecting this invitation, you can ignore this email."
        );
    }

    private EmailMessage passwordReset(UserAccount user) {
        String token = JwtTokenService.generateRandomToken(32);
        user.setResetTokenHash(JwtTokenService.sha256Hex(token));
        user.setResetExpiresAt(Instant.now().plus(RESET_TTL));
        userAccountRepository.save(user);
        return render(
                user,
                "Reset your " + mailProperties.fromName() + " password",
                "We received a request to reset your password. Select the button below to choose a new one.",
                "Reset password",
                mailProperties.portalBaseUrl() + "/reset-password?token=" + token,
                "This link expires in 1 hour and can be used once. If you did not request this, you can ignore this email and your password will not change."
        );
    }

    private EmailMessage passwordChanged(UserAccount user) {
        return render(
                user,
                "Your " + mailProperties.fromName() + " password was changed",
                "The password for your account was changed, and other devices will need to sign in again.",
                "Sign in",
                mailProperties.portalBaseUrl() + "/login",
                "If you did not make this change, reset your password immediately and contact your administrator."
        );
    }

    private EmailMessage render(UserAccount user, String subject, String body, String action, String link, String note) {
        String greeting = "Hello " + user.getFullName() + ",";
        String html = """
                <!DOCTYPE html>
                <html lang="en">
                <head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>%1$s</title></head>
                <body style="margin:0;padding:24px;background:#f4f5f7;font-family:Arial,Helvetica,sans-serif;color:#1f2937;">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="max-width:560px;background:#ffffff;border-radius:8px;">
                <tr><td style="padding:32px;font-size:16px;line-height:24px;">
                <p style="margin:0 0 24px;font-size:18px;font-weight:bold;">%2$s</p>
                <p style="margin:0 0 16px;">%3$s</p>
                <p style="margin:0 0 24px;">%4$s</p>
                <p style="margin:0 0 24px;"><a href="%6$s" style="display:inline-block;padding:12px 24px;background:#1d4ed8;color:#ffffff;text-decoration:none;border-radius:6px;font-weight:bold;">%5$s</a></p>
                <p style="margin:0 0 16px;font-size:14px;line-height:20px;color:#4b5563;">If the button does not work, copy this link into your browser:<br><a href="%6$s" style="color:#1d4ed8;word-break:break-all;">%6$s</a></p>
                <p style="margin:0;font-size:14px;line-height:20px;color:#4b5563;">%7$s</p>
                </td></tr></table>
                </td></tr></table>
                </body>
                </html>
                """.formatted(
                escape(subject), escape(mailProperties.fromName()), escape(greeting), escape(body),
                escape(action), escape(link), escape(note));
        String text = String.join("\n\n", greeting, body, action + ": " + link, note, mailProperties.fromName()) + "\n";
        return new EmailMessage(user.getEmail(), subject, html, text);
    }

    private static String escape(String value) {
        return HtmlUtils.htmlEscape(value, "UTF-8");
    }
}
