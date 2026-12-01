package com.ims.common.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ims.common.audit.snapshot.IdentitySnapshots.TenantSettingSnapshot;
import com.ims.config.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditRecorderTest {

    private final AuditEventRepository repository = mock(AuditEventRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-10-26T10:15:30Z"), ZoneOffset.UTC);

    @SuppressWarnings("unchecked")
    private AuditRecorder newRecorder() {
        var clockProvider = mock(org.springframework.beans.factory.ObjectProvider.class);
        when(clockProvider.getIfAvailable(any())).thenReturn(fixedClock);
        var txManager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        return new AuditRecorder(repository, objectMapper, clockProvider, txManager);
    }

    @Test
    void noOpEditSuppressesAuditRow() {
        AuditRecorder recorder = newRecorder();
        UUID tenantId = UUID.randomUUID();
        UUID settingId = UUID.randomUUID();
        TenantSettingSnapshot snap = new TenantSettingSnapshot(settingId, "org.date_format", "YYYY-MM-DD", "STRING");

        Optional<AuditEvent> res = TenantContext.callUncheckedAs(tenantId, () ->
                recorder.record(IdentityAuditEntry.upsertSetting(snap, snap))
        );

        assertThat(res).isEmpty();
        verify(repository, never()).save(any());
    }

    @Test
    void duplicateEventKeySkipsInsert() {
        AuditRecorder recorder = newRecorder();
        UUID tenantId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        when(repository.existsByEventKey("evt-dup-1")).thenReturn(true);

        AuditEntry entry = new AuditEntry(
                AuditCategory.COLLABORATION_IO, AuditEntityType.IMPORT_JOB, sessionId, "parts.csv",
                AuditAction.IMPORT, AuditOutcome.SUCCESS, null, null, "evt-dup-1", null, null, Map.of()
        );
        Optional<AuditEvent> res = TenantContext.callUncheckedAs(tenantId, () -> recorder.record(entry));

        assertThat(res).isEmpty();
        verify(repository, never()).save(any());
    }

    @Test
    void unboundAuditContextFallsBackToDefaultUnknown() {
        AuditRecorder recorder = newRecorder();
        UUID tenantId = UUID.randomUUID();
        UUID settingId = UUID.randomUUID();
        TenantSettingSnapshot before = new TenantSettingSnapshot(settingId, "org.date_format", "YYYY-MM-DD", "STRING");
        TenantSettingSnapshot after = new TenantSettingSnapshot(settingId, "org.date_format", "DD/MM/YYYY", "STRING");

        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Optional<AuditEvent> res = TenantContext.callUncheckedAs(tenantId, () ->
                recorder.record(IdentityAuditEntry.upsertSetting(before, after))
        );

        assertThat(res).isPresent();
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(repository).save(captor.capture());

        AuditEvent saved = captor.getValue();
        assertThat(saved.getActorType()).isEqualTo("DEFAULT");
        assertThat(saved.getActorName()).isEqualTo("Unknown");
        assertThat(saved.getCategory()).isEqualTo("IDENTITY_ACCESS");
        assertThat(saved.getEntityType()).isEqualTo("TENANT_SETTING");
        assertThat(saved.getAction()).isEqualTo("EDIT");
        assertThat(saved.getOutcome()).isEqualTo("SUCCESS");
        assertThat(saved.getChanges()).extracting(JsonChanges.FieldDiff::field).containsExactly("settingValue");
        assertThat(saved.getOccurredAt()).isEqualTo(Instant.parse("2026-10-26T10:15:30Z"));
    }
}
