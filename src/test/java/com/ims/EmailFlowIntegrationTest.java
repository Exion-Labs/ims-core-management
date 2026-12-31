package com.ims;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.email.EmailDispatcher;
import com.ims.common.email.EmailOutboxMessage;
import com.ims.common.email.EmailOutboxMessage.Status;
import com.ims.common.email.EmailOutboxRepository;
import com.ims.common.email.EmailTemplate;
import com.ims.common.email.SmtpEmailSender;
import com.ims.config.security.JwtTokenService;
import com.ims.identity.domain.model.UserAccount;
import com.ims.identity.infrastructure.persistence.UserAccountRepository;
import com.ims.identity.spi.TenantProvisioningPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Sends real SMTP messages to Mailpit and completes each flow using the emailed link. */
@SpringBootTest(properties = "ims.mail.portal-base-url=https://portal.example.test/")
@AutoConfigureMockMvc
@Testcontainers
class EmailFlowIntegrationTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:latest")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025));

    @DynamicPropertySource
    static void mailProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", mailpit::getHost);
        registry.add("spring.mail.port", () -> mailpit.getMappedPort(1025));
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TenantProvisioningPort tenantProvisioningPort;
    @Autowired private EmailDispatcher dispatcher;
    @Autowired private EmailOutboxRepository outbox;
    @Autowired private UserAccountRepository users;
    @MockitoSpyBean private SmtpEmailSender sender;

    @Value("${ims.security.proxy-secret}")
    private String proxySecret;

    private TenantProvisioningPort.AuthTokensResponse tenant;
    private String suffix;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        tenant = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Mail <b>Corp</b> " + suffix, "mail-" + suffix, "admin-" + suffix + "@mail.test",
                "Mail Admin", "OldPass123!", "USD", "UTC", "ENTERPRISE"), true);
    }

    @Test
    void invitedUserActivatesAccountFromEmailedLinkExactlyOnce() throws Exception {
        String email = "invitee-" + suffix + "@mail.test";
        UserAccount invited = invite(email);
        assertThat(invited.getInviteTokenHash()).isNull();

        dispatcher.dispatchBatch();

        JsonNode mail = onlyMailTo(email);
        assertThat(mail.at("/From/Address").asText()).isEqualTo("no-reply@notify.exionlabs.dev");
        assertThat(mail.at("/From/Name").asText()).isEqualTo("ERP");
        assertThat(mail.get("HTML").asText()).contains("&lt;b&gt;Corp").doesNotContain("<b>Corp");
        String token = tokenFrom(mail, "https://portal.example.test/accept-invite?token=");

        invited = users.findById(invited.getId()).orElseThrow();
        assertThat(invited.getInviteTokenHash()).isEqualTo(JwtTokenService.sha256Hex(token)).isNotEqualTo(token);
        assertThat(statuses(invited.getId())).containsExactly(Status.SENT);

        acceptInvite(token).andExpect(status().isOk());
        acceptInvite(token).andExpect(status().isNotFound());
        login(email, "NewPass123!").andExpect(status().isOk());

        resend(invited.getId()).andExpect(status().isConflict());
    }

    @Test
    void expiredInvitationIsRejectedAndResendReplacesTheLink() throws Exception {
        String email = "late-" + suffix + "@mail.test";
        UserAccount invited = invite(email);
        dispatcher.dispatchBatch();
        String firstToken = tokenFrom(onlyMailTo(email), "/accept-invite?token=");

        invited = users.findById(invited.getId()).orElseThrow();
        invited.setInviteExpiresAt(Instant.now().minusSeconds(1));
        users.save(invited);
        acceptInvite(firstToken).andExpect(status().isNotFound());

        resend(invited.getId()).andExpect(status().isNoContent());
        resend(invited.getId()).andExpect(status().isTooManyRequests());
        dispatcher.dispatchBatch();

        String secondToken = mailsTo(email).stream()
                .map(m -> tokenFrom(m, "/accept-invite?token="))
                .filter(t -> !t.equals(firstToken)).findFirst().orElseThrow();
        acceptInvite(firstToken).andExpect(status().isNotFound());
        acceptInvite(secondToken).andExpect(status().isOk());
    }

    @Test
    void passwordResetWorksOnceRevokesSessionsAndSendsConfirmation() throws Exception {
        String known = "admin-" + suffix + "@mail.test";
        String unknown = "nobody-" + suffix + "@mail.test";
        String knownBody = forgot(known).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String unknownBody = forgot(unknown).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(knownBody).isEqualTo(unknownBody);
        forgot(known).andExpect(status().isOk()).andExpect(content().string(knownBody));

        dispatcher.dispatchBatch();
        assertThat(mailsTo(unknown)).isEmpty();
        String token = tokenFrom(onlyMailTo(known), "https://portal.example.test/reset-password?token=");

        reset(token).andExpect(status().isNoContent());
        reset(token).andExpect(status().is4xxClientError());
        login(known, "OldPass123!").andExpect(status().isUnauthorized());
        login(known, "NewPass123!").andExpect(status().isOk());
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", tenant.refreshToken()))
                .andExpect(status().isUnauthorized());

        dispatcher.dispatchBatch();
        assertThat(mailsTo(known)).extracting(m -> m.get("Subject").asText())
                .containsExactlyInAnyOrder("Reset your ERP password", "Your ERP password was changed");
    }

    @Test
    void smtpOutageDoesNotBreakInvitesOrHealthAndIsRetried() throws Exception {
        doThrow(new MailSendException("smtp down")).when(sender).send(any());
        String email = "retry-" + suffix + "@mail.test";
        UserAccount invited = invite(email);
        dispatcher.dispatchBatch();

        EmailOutboxMessage row = outbox.findByUserIdOrderByCreatedAtAsc(invited.getId()).getFirst();
        assertThat(row.getStatus()).isEqualTo(Status.PENDING);
        assertThat(row.getAttempts()).isEqualTo(1);
        assertThat(row.getLastError()).contains("smtp down");
        assertThat(row.getNextAttemptAt()).isAfter(Instant.now());
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());

        org.mockito.Mockito.reset(sender);
        makeDue(row);
        dispatcher.dispatchBatch();
        assertThat(mailsTo(email)).hasSize(1);
        assertThat(statuses(invited.getId())).containsExactly(Status.SENT);
    }

    @Test
    void newerRequestSupersedesUnsentOneAndFifthFailureIsFinal() throws Exception {
        doThrow(new MailSendException("smtp down")).when(sender).send(any());
        UserAccount invited = invite("final-" + suffix + "@mail.test");
        resend(invited.getId()).andExpect(status().isNoContent());
        assertThat(statuses(invited.getId())).containsExactly(Status.SUPERSEDED, Status.PENDING);

        for (int i = 0; i < 5; i++) {
            dispatcher.dispatchBatch();
            EmailOutboxMessage row = outbox.findByUserIdOrderByCreatedAtAsc(invited.getId()).getLast();
            assertThat(row.getAttempts()).isEqualTo(i + 1);
            if (i < 4) {
                makeDue(row);
            }
        }
        assertThat(statuses(invited.getId())).containsExactly(Status.SUPERSEDED, Status.FAILED);
    }

    @Test
    void recoveryRequestsAreLimitedPerClientIp() throws Exception {
        String ip = "203.0.113.77";
        for (int i = 0; i < 20; i++) {
            forgot("ip" + i + "-" + suffix + "@mail.test", ip).andExpect(status().isOk());
        }
        forgot("ip-last-" + suffix + "@mail.test", ip).andExpect(status().isTooManyRequests());
    }

    private void makeDue(EmailOutboxMessage row) {
        row.setNextAttemptAt(Instant.now().minusSeconds(1));
        outbox.save(row);
    }

    private List<Status> statuses(UUID userId) {
        return outbox.findByUserIdOrderByCreatedAtAsc(userId).stream()
                .peek(m -> assertThat(m.getTemplate()).isEqualTo(EmailTemplate.USER_INVITE))
                .map(EmailOutboxMessage::getStatus).toList();
    }

    private UserAccount invite(String email) throws Exception {
        mockMvc.perform(post("/api/v1/settings/users/invite")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                        .header("X-Proxy-Secret", proxySecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("email", email, "fullName", "New User", "roleIds", List.of()))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.email").value(email))
                .andExpect(jsonPath("$.inviteToken").doesNotExist());
        return users.findByEmailIgnoreCase(email).orElseThrow();
    }

    private ResultActions resend(UUID userId) throws Exception {
        return mockMvc.perform(post("/api/v1/settings/users/{id}/resend-invite", userId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenant.accessToken())
                .header("X-Proxy-Secret", proxySecret));
    }

    private ResultActions acceptInvite(String token) throws Exception {
        return postJson("/api/v1/auth/accept-invite",
                Map.of("inviteToken", token, "fullName", "New User", "password", "NewPass123!"));
    }

    private ResultActions login(String email, String password) throws Exception {
        return postJson("/api/v1/auth/login", Map.of("email", email, "password", password));
    }

    private ResultActions reset(String token) throws Exception {
        return postJson("/api/v1/auth/reset-password", Map.of("resetToken", token, "newPassword", "NewPass123!"));
    }

    private ResultActions forgot(String email) throws Exception {
        return forgot(email, "198.51.100.10");
    }

    private ResultActions forgot(String email, String ip) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/forgot-password")
                .header("X-Proxy-Secret", proxySecret)
                .header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email))));
    }

    private ResultActions postJson(String path, Map<String, ?> body) throws Exception {
        return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private JsonNode onlyMailTo(String email) throws Exception {
        List<JsonNode> mails = mailsTo(email);
        assertThat(mails).hasSize(1);
        return mails.getFirst();
    }

    private List<JsonNode> mailsTo(String email) throws Exception {
        String query = URLEncoder.encode("to:\"" + email + "\"", StandardCharsets.UTF_8);
        List<JsonNode> result = new java.util.ArrayList<>();
        for (JsonNode m : mailpitGet("/api/v1/search?query=" + query).get("messages")) {
            result.add(mailpitGet("/api/v1/message/" + m.get("ID").asText()));
        }
        return result;
    }

    private JsonNode mailpitGet(String path) throws Exception {
        URI uri = URI.create("http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025) + path);
        return objectMapper.readTree(HTTP.send(HttpRequest.newBuilder(uri).build(),
                HttpResponse.BodyHandlers.ofString()).body());
    }

    private static String tokenFrom(JsonNode mail, String linkPrefix) {
        Pattern pattern = Pattern.compile(Pattern.quote(linkPrefix) + "([A-Za-z0-9_-]+)");
        Matcher text = pattern.matcher(mail.get("Text").asText());
        Matcher html = pattern.matcher(mail.get("HTML").asText());
        assertThat(text.find()).isTrue();
        assertThat(html.find()).isTrue();
        assertThat(html.group(1)).isEqualTo(text.group(1));
        return text.group(1);
    }
}
