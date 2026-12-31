package com.ims.accounting.application;

import com.ims.accounting.domain.model.Season;
import com.ims.accounting.infrastructure.persistence.SeasonRepository;
import com.ims.common.audit.AccountingAuditEntry;
import com.ims.common.audit.AuditAction;
import com.ims.common.audit.AuditEntityType;
import com.ims.common.audit.AuditRecorder;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Seasons can overlap, because they are only used to choose the dates of a report. */
@Service
public class SeasonService {

    public record SeasonView(UUID id, String name, LocalDate startDate, LocalDate endDate) {}

    public record SaveSeasonCommand(
            @NotBlank(message = "name is required") @Size(max = 100) String name,
            @NotNull(message = "startDate is required") LocalDate startDate,
            @NotNull(message = "endDate is required") LocalDate endDate
    ) {}

    private final SeasonRepository repository;
    private final AuditRecorder auditRecorder;

    public SeasonService(SeasonRepository repository, AuditRecorder auditRecorder) {
        this.repository = repository;
        this.auditRecorder = auditRecorder;
    }

    @Transactional(readOnly = true)
    public List<SeasonView> list() {
        return repository.findAllByOrderByStartDateDescNameAsc().stream().map(SeasonService::toView).toList();
    }

    @Transactional
    public SeasonView create(SaveSeasonCommand cmd) {
        return save(new Season(), new UUID(0, 0), cmd, AuditAction.CREATE);
    }

    @Transactional
    public SeasonView update(UUID id, SaveSeasonCommand cmd) {
        return save(require(id), id, cmd, AuditAction.EDIT);
    }

    @Transactional
    public void delete(UUID id) {
        Season season = require(id);
        repository.delete(season);
        audit(season, AuditAction.DELETE);
    }

    private SeasonView save(Season season, UUID ownId, SaveSeasonCommand cmd, AuditAction action) {
        String name = cmd.name().trim();
        if (cmd.endDate().isBefore(cmd.startDate())) {
            throw new ValidationException("endDate cannot be earlier than startDate");
        }
        if (repository.existsByNameIgnoreCaseAndIdNot(name, ownId)) {
            throw new ConflictException("A season with this name already exists");
        }
        season.update(name, cmd.startDate(), cmd.endDate());
        Season saved = repository.saveAndFlush(season);
        audit(saved, action);
        return toView(saved);
    }

    private Season require(UUID id) {
        return repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Season not found"));
    }

    private static SeasonView toView(Season s) {
        return new SeasonView(s.getId(), s.getName(), s.getStartDate(), s.getEndDate());
    }

    private void audit(Season season, AuditAction action) {
        auditRecorder.record(AccountingAuditEntry.action(action, AuditEntityType.SEASON, season.getId(), season.getName(), null,
                Map.of("startDate", season.getStartDate().toString(), "endDate", season.getEndDate().toString())));
    }
}
