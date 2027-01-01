package com.ims.identity.api;

import com.ims.common.ratelimit.RequestRateLimiter;
import com.ims.identity.application.AuthenticationService;
import com.ims.identity.spi.TenantProvisioningPort;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthControllerSignupTest {

    private final TenantProvisioningPort provisioning = mock(TenantProvisioningPort.class);
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new AuthController(
            provisioning, mock(AuthenticationService.class), mock(RequestRateLimiter.class))).build();

    @Test
    void signupForwardsASupportedBusinessTypeAndRejectsOthers() throws Exception {
        signUp("SALON", 201);
        signUp("BAKERY", 400);

        ArgumentCaptor<TenantProvisioningPort.ProvisionTenantCommand> command =
                ArgumentCaptor.forClass(TenantProvisioningPort.ProvisionTenantCommand.class);
        verify(provisioning).registerTenant(command.capture(), eq(false));
        assertThat(command.getValue().businessVertical()).isEqualTo("SALON");
        verifyNoMoreInteractions(provisioning);
    }

    private void signUp(String businessType, int expectedStatus) throws Exception {
        mockMvc.perform(post("/api/v1/auth/register-tenant").contentType(MediaType.APPLICATION_JSON).content("""
                {"tenantName":"Acme","tenantSlug":"acme","adminEmail":"a@acme.dev","adminFullName":"Admin",
                 "adminPassword":"Password123!","businessVertical":"%s"}""".formatted(businessType)))
                .andExpect(status().is(expectedStatus));
    }
}
