package com.ims.common.sequence;

import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.IdentityAuditEntry;
import com.ims.common.audit.snapshot.IdentitySnapshots.ReferenceSequenceSnapshot;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Generates atomic, gap-free per-tenant reference codes (PO-0001, BO-0001, SO-0001, RMA-0001, TO-0001)
 * by acquiring a JPA PESSIMISTIC_WRITE row lock.
 */
@Service
public class ReferenceSequenceService {

    private final ReferenceSequenceRepository repository;
    private final AuditRecorder auditRecorder;

    public ReferenceSequenceService(ReferenceSequenceRepository repository, AuditRecorder auditRecorder) {
        this.repository = repository;
        this.auditRecorder = auditRecorder;
    }

    @Transactional
    public String nextReference(String sequenceKey) {
        ReferenceSequence seq = repository.findBySequenceKeyForUpdate(sequenceKey)
                .orElseGet(() -> {
                    ReferenceSequence created = new ReferenceSequence();
                    created.setSequenceKey(sequenceKey);
                    created.setPrefix(sequenceKey + "-");
                    created.setPadding(4);
                    created.setNextValue(1L);
                    return repository.saveAndFlush(created);
                });
        String ref = seq.formatCurrentAndIncrement();
        repository.save(seq);
        return ref;
    }

    @Transactional(readOnly = true)
    public List<ReferenceSequence> listAll() {
        return repository.findAllByOrderBySequenceKeyAsc();
    }

    @Transactional
    public ReferenceSequence updateFormat(String sequenceKey, String prefix, int padding, long nextValue) {
        ReferenceSequence existing = repository.findBySequenceKeyForUpdate(sequenceKey).orElse(null);
        ReferenceSequenceSnapshot before = existing != null ? toSnapshot(existing) : null;
        ReferenceSequence seq = existing != null ? existing : new ReferenceSequence();
        if (existing == null) {
            seq.setSequenceKey(sequenceKey);
        }
        seq.setPrefix(prefix);
        seq.setPadding(padding);
        seq.setNextValue(Math.max(1L, nextValue));
        ReferenceSequence saved = repository.save(seq);
        auditRecorder.record(IdentityAuditEntry.updateReferenceSequence(before, toSnapshot(saved)));
        return saved;
    }

    @Transactional
    public void seedDefaultsIfEmpty() {
        String[][] defaults = {
                {"PO", "PO-"},
                {"BO", "BO-"},
                {"SO", "SO-"},
                {"APT", "APT-"},
                {"RMA", "RMA-"},
                {"RTV", "RTV-"},
                {"RCPT", "RCPT-"},
                {"TO", "TO-"}
        };
        for (String[] def : defaults) {
            if (repository.findBySequenceKey(def[0]).isEmpty()) {
                ReferenceSequence seq = new ReferenceSequence();
                seq.setSequenceKey(def[0]);
                seq.setPrefix(def[1]);
                seq.setPadding(4);
                seq.setNextValue(1L);
                repository.save(seq);
            }
        }
    }

    private ReferenceSequenceSnapshot toSnapshot(ReferenceSequence s) {
        return new ReferenceSequenceSnapshot(s.getId(), s.getSequenceKey(), s.getPrefix(), s.getPadding(), s.getNextValue());
    }
}
