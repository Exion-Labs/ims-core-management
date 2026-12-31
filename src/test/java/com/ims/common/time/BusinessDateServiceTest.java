package com.ims.common.time;

import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantReadPort;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BusinessDateServiceTest {

    private final UUID tenantId = UUID.randomUUID();
    private final TenantReadPort tenants = mock(TenantReadPort.class);
    private final BusinessDateService service = new BusinessDateService(tenants);

    @Test
    void usesTheTenantTimeZone() {
        // These zones are 25 hours apart, so their dates always differ.
        assertThat(todayIn("Pacific/Kiritimati")).isAfter(todayIn("Pacific/Pago_Pago"));
        assertThat(todayIn("not-a-zone")).isEqualTo(todayIn("UTC"));
    }

    @Test
    void rejectsOnlyDatesAfterToday() {
        useZone("Asia/Colombo");
        TenantContext.callUncheckedAs(tenantId, () -> {
            LocalDate today = LocalDate.now(ZoneId.of("Asia/Colombo"));
            assertThat(service.resolveDate(null, "d")).isEqualTo(today);
            assertThat(service.resolveDate(today.minusYears(1), "d")).isEqualTo(today.minusYears(1));
            assertThatThrownBy(() -> service.resolveDate(today.plusDays(1), "d")).isInstanceOf(ValidationException.class);

            Instant tomorrow = today.plusDays(1).atStartOfDay(ZoneId.of("Asia/Colombo")).toInstant();
            assertThat(service.resolveInstant(tomorrow.minusSeconds(1), "t")).isEqualTo(tomorrow.minusSeconds(1));
            assertThatThrownBy(() -> service.resolveInstant(tomorrow, "t")).isInstanceOf(ValidationException.class);
            return null;
        });
    }

    private LocalDate todayIn(String zone) {
        useZone(zone);
        return TenantContext.callUncheckedAs(tenantId, service::today);
    }

    private void useZone(String zone) {
        when(tenants.findById(tenantId)).thenReturn(Optional.of(new TenantReadPort.TenantSummary(
                tenantId, "T", "t", "ACTIVE", "LKR", zone, Instant.now())));
    }
}
