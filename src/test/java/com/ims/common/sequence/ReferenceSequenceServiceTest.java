package com.ims.common.sequence;

import com.ims.common.audit.AuditRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReferenceSequenceServiceTest {

    @Mock
    private ReferenceSequenceRepository repository;

    @Mock
    private AuditRecorder auditRecorder;

    @InjectMocks
    private ReferenceSequenceService service;

    @Test
    void nextReferenceCreatesSequenceWhenMissingAndFormatsIncrement() {
        when(repository.findBySequenceKeyForUpdate("PO")).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(ReferenceSequence.class))).thenAnswer(inv -> inv.getArgument(0));
        when(repository.save(any(ReferenceSequence.class))).thenAnswer(inv -> inv.getArgument(0));

        String ref = service.nextReference("PO");

        assertThat(ref).isEqualTo("PO-0001");
        verify(repository).saveAndFlush(any(ReferenceSequence.class));
        verify(repository).save(any(ReferenceSequence.class));
    }

    @Test
    void updateFormatAndListAllAndSeedDefaults() {
        ReferenceSequence existing = new ReferenceSequence();
        existing.setSequenceKey("SO");
        existing.setPrefix("SO-");
        existing.setPadding(4);
        existing.setNextValue(5L);

        when(repository.findBySequenceKeyForUpdate("SO")).thenReturn(Optional.of(existing));
        when(repository.save(any(ReferenceSequence.class))).thenAnswer(inv -> inv.getArgument(0));
        when(repository.findAllByOrderBySequenceKeyAsc()).thenReturn(List.of(existing));
        when(repository.findBySequenceKey(any())).thenReturn(Optional.empty());

        ReferenceSequence updated = service.updateFormat("SO", "ORD-", 5, 0L);
        assertThat(updated.getPrefix()).isEqualTo("ORD-");
        assertThat(updated.getPadding()).isEqualTo(5);
        assertThat(updated.getNextValue()).isEqualTo(1L);
        verify(auditRecorder).record(any());

        assertThat(service.listAll()).containsExactly(existing);

        service.seedDefaultsIfEmpty();
        verify(repository, times(8)).save(any(ReferenceSequence.class)); // 1 update + 7 seeded
    }
}
