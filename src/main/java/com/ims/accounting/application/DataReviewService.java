package com.ims.accounting.application;

import com.ims.accounting.domain.model.DataReviewItem;
import com.ims.accounting.infrastructure.persistence.DataReviewItemRepository;
import com.ims.accounting.spi.DataReviewSource;
import com.ims.accounting.spi.DataReviewType;
import com.ims.common.audit.AccountingAuditEntry;
import com.ims.common.audit.AuditContext;
import com.ims.common.audit.AuditRecorder;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ForbiddenException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Lists records saved before the calculation rules changed, and applies the user's decision on each one. */
@Service
public class DataReviewService {

    public record DataReviewItemView(
            DataReviewType type,
            DataReviewType.Correction correction,
            UUID entityId,
            UUID documentId,
            String reference,
            String description,
            BigDecimal quantity,
            BigDecimal currentPrice,
            BigDecimal suggestedPrice,
            BigDecimal amount,
            String currency,
            boolean canResolve
    ) {}

    public record ResolveDataReviewCommand(
            @NotNull(message = "type is required") DataReviewType type,
            @NotNull(message = "entityId is required") UUID entityId,
            @NotNull(message = "resolution is required") DataReviewItem.Resolution resolution,
            @Digits(integer = 13, fraction = 6) BigDecimal price,
            @NotBlank(message = "reason is required") @Size(max = 500) String reason
    ) {}

    private final DataReviewItemRepository repository;
    private final Map<DataReviewType, DataReviewSource> sources = new EnumMap<>(DataReviewType.class);
    private final AuditRecorder auditRecorder;

    public DataReviewService(DataReviewItemRepository repository, List<DataReviewSource> sources, AuditRecorder auditRecorder) {
        this.repository = repository;
        this.auditRecorder = auditRecorder;
        sources.forEach(source -> source.types().forEach(type -> this.sources.put(type, source)));
    }

    @Transactional(readOnly = true)
    public List<DataReviewItemView> listOpen() {
        Map<DataReviewType, Map<UUID, DataReviewItem>> saved = repository.findByResolutionIsNullOrderByEntityIdAsc().stream()
                .collect(Collectors.groupingBy(DataReviewItem::getReviewType,
                        Collectors.toMap(DataReviewItem::getEntityId, Function.identity())));
        List<DataReviewItemView> result = new ArrayList<>();
        sources.forEach((type, source) -> {
            Map<UUID, DataReviewItem> items = saved.getOrDefault(type, Map.of());
            List<UUID> ids = type.correction() == DataReviewType.Correction.RECALCULATE
                    ? source.detect(type) : List.copyOf(items.keySet());
            if (ids.isEmpty()) {
                return;
            }
            boolean canResolve = has(source.requiredPermission());
            source.describe(type, ids).forEach((id, d) -> result.add(new DataReviewItemView(
                    type, type.correction(), id, d.documentId(), d.reference(), d.description(), d.quantity(),
                    d.currentPrice(), items.containsKey(id) ? items.get(id).getSuggestedPrice() : null,
                    d.amount(), d.currency(), canResolve)));
        });
        return result;
    }

    @Transactional
    public void resolve(ResolveDataReviewCommand cmd) {
        DataReviewType type = cmd.type();
        DataReviewSource source = sources.get(type);
        if (!has(source.requiredPermission())) {
            throw new ForbiddenException("This decision requires the permission " + source.requiredPermission());
        }
        boolean correct = cmd.resolution() == DataReviewItem.Resolution.CORRECT;
        boolean needsPrice = correct && type.correction() == DataReviewType.Correction.ENTER_PRICE;
        if (needsPrice && (cmd.price() == null || cmd.price().signum() <= 0)) {
            throw new ValidationException("Enter a price greater than 0, or confirm the entry as it is");
        }
        if (!needsPrice && cmd.price() != null) {
            throw new ValidationException("A price does not apply to this decision");
        }
        String reason = cmd.reason().trim();

        if (type.correction() == DataReviewType.Correction.RECALCULATE) {
            if (!correct) {
                throw new ValidationException("A payment status can only be recalculated");
            }
            source.correct(type, cmd.entityId(), null, reason);
            return;
        }

        DataReviewItem item = repository.findForUpdate(type, cmd.entityId())
                .orElseThrow(() -> new ResourceNotFoundException("Review entry not found: " + cmd.entityId()));
        if (item.isResolved()) {
            throw new ConflictException("This entry has already been reviewed");
        }
        DataReviewSource.Details details = source.describe(type, List.of(cmd.entityId())).get(cmd.entityId());
        if (details == null) {
            throw new ConflictException("This entry has changed and no longer needs a review");
        }
        if (correct) {
            source.correct(type, cmd.entityId(), cmd.price(), reason);
        } else {
            source.keep(type, cmd.entityId(), reason);
            auditRecorder.record(AccountingAuditEntry.confirmedAsIs(details.auditCategory(), details.documentType(),
                    details.documentId(), details.reference(), reason, type.name(), cmd.entityId()));
        }
        item.resolve(cmd.resolution(), reason, AuditContext.currentActorId());
        repository.saveAndFlush(item);
    }

    private static boolean has(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
