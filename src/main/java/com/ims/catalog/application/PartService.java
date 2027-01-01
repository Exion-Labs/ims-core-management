package com.ims.catalog.application;

import com.ims.catalog.domain.model.*;
import com.ims.catalog.domain.service.PartParameterValidator;
import com.ims.catalog.infrastructure.persistence.*;
import com.ims.catalog.spi.PartPurchaseUsagePort;
import com.ims.shared.exception.*;

import com.ims.collaboration.spi.ImportModels;
import com.ims.collaboration.spi.TabularExportPort;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.CatalogAuditEntry;
import com.ims.common.audit.snapshot.CatalogSnapshots.ParameterTemplateSnapshot;
import com.ims.common.audit.snapshot.CatalogSnapshots.PartParameterSnapshot;
import com.ims.common.audit.snapshot.CatalogSnapshots.PartSnapshot;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.common.events.PartCreatedEvent;
import com.ims.common.events.PartThresholdUpdatedEvent;
import com.ims.common.outbox.OutboxWriter;
import com.ims.config.tenant.TenantContext;
import com.ims.stock.spi.StockReadPort;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiresFeature(Feature.PARTS)
public class PartService {

    public static final Pattern INTERNAL_SKU_PATTERN = Pattern.compile("^[A-Z]{1,3}-\\d{3}$");

    public record IpnAvailabilityView(
            boolean available,
            boolean validFormat,
            UUID existingPartId,
            String existingIpn,
            String existingName
    ) {}

    public static String normalizeAndValidateIpn(String rawIpn) {
        if (rawIpn == null || rawIpn.isBlank()) {
            throw new ValidationException("SKU / Item Code is required");
        }
        String normalized = rawIpn.trim().toUpperCase(Locale.ROOT);
        if (!INTERNAL_SKU_PATTERN.matcher(normalized).matches()) {
            throw new ValidationException(
                    "SKU / Item Code must be 1–3 uppercase letters, a hyphen, and 3 digits (e.g. A-001, EL-001, SCN-001)"
            );
        }
        return normalized;
    }

    public static String normalizeRevision(String rawRevision) {
        if (rawRevision == null || rawRevision.isBlank()) {
            return "A";
        }
        return rawRevision.trim().toUpperCase(Locale.ROOT);
    }

    public record ParameterTemplateView(
            UUID id,
            String name,
            String units,
            String description,
            String choices,
            boolean checkbox,
            UUID defaultCategoryId,
            String defaultCategoryPath,
            Instant createdAt
    ) {}

    public record PartParameterView(
            UUID id,
            UUID partId,
            UUID templateId,
            String templateName,
            String templateUnits,
            boolean checkbox,
            String valueText,
            Double valueNumeric,
            Instant updatedAt
    ) {}

    public record PartView(
            UUID id,
            String ipn,
            String name,
            String description,
            UUID categoryId,
            String categoryName,
            String categoryPathString,
            String revision,
            UUID revisionOfId,
            UUID variantOfId,
            String unit,
            BigDecimal minimumStock,
            boolean active,
            boolean locked,
            boolean assembly,
            boolean component,
            boolean trackable,
            boolean purchaseable,
            boolean salable,
            boolean virtual,
            Map<String, Object> metadata,
            List<PartParameterView> parameters,
            Instant createdAt,
            Instant updatedAt,
            String itemType,
            Integer serviceDurationMins,
            int serviceBufferMins
    ) {}

    public record InitialParameterInput(
            UUID templateId,
            String value
    ) {}

    public record CreatePartCommand(
            @NotBlank(message = "ipn is required") @Size(max = 100) String ipn,
            @NotBlank(message = "name is required") @Size(max = 200) String name,
            String description,
            UUID categoryId,
            @Size(max = 32) String revision,
            UUID revisionOfId,
            UUID variantOfId,
            @Size(max = 32) String unit,
            @PositiveOrZero(message = "minimumStock must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal minimumStock,
            Boolean active,
            Boolean locked,
            Boolean assembly,
            Boolean component,
            Boolean trackable,
            Boolean purchaseable,
            Boolean salable,
            Boolean virtual,
            Map<String, Object> metadata,
            List<InitialParameterInput> parameters,
            String itemType,
            @Min(5) @Max(1440) Integer serviceDurationMins,
            @Min(0) @Max(240) Integer serviceBufferMins
    ) {
        public CreatePartCommand(
                String ipn, String name, String description, UUID categoryId, String revision,
                UUID revisionOfId, UUID variantOfId, String unit, BigDecimal minimumStock,
                Boolean active, Boolean locked, Boolean assembly, Boolean component, Boolean trackable,
                Boolean purchaseable, Boolean salable, Boolean virtual,
                Map<String, Object> metadata, List<InitialParameterInput> parameters
        ) {
            this(ipn, name, description, categoryId, revision, revisionOfId, variantOfId, unit, minimumStock,
                    active, locked, assembly, component, trackable, purchaseable, salable, virtual,
                    metadata, parameters, null, null, null);
        }
    }

    public record UpdatePartCommand(
            @Size(max = 100) String ipn,
            @Size(max = 200) String name,
            String description,
            UUID categoryId,
            @Size(max = 32) String revision,
            UUID revisionOfId,
            UUID variantOfId,
            @Size(max = 32) String unit,
            @PositiveOrZero(message = "minimumStock must be >= 0")
            @Digits(integer = 15, fraction = 4)
            BigDecimal minimumStock,
            Boolean active,
            Boolean locked,
            Boolean assembly,
            Boolean component,
            Boolean trackable,
            Boolean purchaseable,
            Boolean salable,
            Boolean virtual,
            Map<String, Object> metadata,
            String itemType,
            @Min(5) @Max(1440) Integer serviceDurationMins,
            @Min(0) @Max(240) Integer serviceBufferMins
    ) {
        public UpdatePartCommand(
                String ipn, String name, String description, UUID categoryId, String revision,
                UUID revisionOfId, UUID variantOfId, String unit, BigDecimal minimumStock,
                Boolean active, Boolean locked, Boolean assembly, Boolean component, Boolean trackable,
                Boolean purchaseable, Boolean salable, Boolean virtual, Map<String, Object> metadata
        ) {
            this(ipn, name, description, categoryId, revision, revisionOfId, variantOfId, unit, minimumStock,
                    active, locked, assembly, component, trackable, purchaseable, salable, virtual,
                    metadata, null, null, null);
        }
    }

    public record CreateParameterTemplateCommand(
            @NotBlank(message = "name is required") @Size(max = 150) String name,
            @Size(max = 50) String units,
            @Size(max = 500) String description,
            @Size(max = 1000) String choices,
            Boolean checkbox,
            UUID defaultCategoryId
    ) {}

    public record UpsertPartParameterCommand(
            UUID templateId,
            @Size(max = 150) String name,
            @NotBlank(message = "value is required") @Size(max = 500) String value
    ) {
        public UpsertPartParameterCommand(UUID templateId, String value) {
            this(templateId, null, value);
        }
    }

    public record PartSearchFilter(
            String q,
            UUID categoryId,
            boolean includeSubcategories,
            Boolean active,
            Boolean assembly,
            Boolean component,
            Boolean trackable,
            Boolean purchaseable,
            Boolean salable,
            Boolean virtual,
            UUID variantOfId,
            UUID revisionOfId,
            UUID paramTemplateId,
            String paramMin,
            String paramMax,
            String paramValueText,
            Boolean lowStock,
            String itemType
    ) {
        public PartSearchFilter(
                String q,
                UUID categoryId,
                boolean includeSubcategories,
                Boolean active,
                Boolean assembly,
                Boolean component,
                Boolean trackable,
                Boolean purchaseable,
                Boolean salable,
                Boolean virtual,
                UUID variantOfId,
                UUID revisionOfId,
                UUID paramTemplateId,
                String paramMin,
                String paramMax,
                String paramValueText
        ) {
            this(q, categoryId, includeSubcategories, active, assembly, component, trackable, purchaseable, salable, virtual,
                    variantOfId, revisionOfId, paramTemplateId, paramMin, paramMax, paramValueText, null, null);
        }
    }

    private final PartRepository partRepository;
    private final PartCategoryRepository categoryRepository;
    private final PartCategoryService categoryService;
    private final ParameterTemplateRepository templateRepository;
    private final PartParameterRepository parameterRepository;
    private final PartParameterValidator parameterValidator;
    private final EntitlementFacade EntitlementFacade;
    private final OutboxWriter outboxWriter;
    private final ApplicationEventPublisher eventPublisher;
    private final TabularExportPort tabularExportPort;
    private final AuditRecorder auditRecorder;
    private final BomItemRepository bomItemRepository;
    private final StockReadPort stockReadPort;
    private final PartPurchaseUsagePort partPurchaseUsagePort;

    public PartService(
            PartRepository partRepository,
            PartCategoryRepository categoryRepository,
            PartCategoryService categoryService,
            ParameterTemplateRepository templateRepository,
            PartParameterRepository parameterRepository,
            PartParameterValidator parameterValidator,
            EntitlementFacade EntitlementFacade,
            OutboxWriter outboxWriter,
            ApplicationEventPublisher eventPublisher,
            TabularExportPort tabularExportPort,
            AuditRecorder auditRecorder,
            BomItemRepository bomItemRepository,
            StockReadPort stockReadPort,
            PartPurchaseUsagePort partPurchaseUsagePort
    ) {
        this.partRepository = partRepository;
        this.categoryRepository = categoryRepository;
        this.categoryService = categoryService;
        this.templateRepository = templateRepository;
        this.parameterRepository = parameterRepository;
        this.parameterValidator = parameterValidator;
        this.EntitlementFacade = EntitlementFacade;
        this.outboxWriter = outboxWriter;
        this.eventPublisher = eventPublisher;
        this.tabularExportPort = tabularExportPort;
        this.auditRecorder = auditRecorder;
        this.bomItemRepository = bomItemRepository;
        this.stockReadPort = stockReadPort;
        this.partPurchaseUsagePort = partPurchaseUsagePort;
    }

    @Transactional(readOnly = true)
    public Page<PartView> searchParts(PartSearchFilter filter, Pageable pageable) {
        final String subtreePrefix;
        if (filter.categoryId() != null && filter.includeSubcategories()) {
            PartCategory cat = categoryService.requireCategory(filter.categoryId());
            subtreePrefix = cat.getPath();
        } else if (filter.categoryId() != null) {
            categoryService.requireCategory(filter.categoryId());
            subtreePrefix = null;
        } else {
            subtreePrefix = null;
        }

        final ParameterTemplate filterTemplate;
        final Double minSi;
        final Double maxSi;
        if (filter.paramTemplateId() != null) {
            filterTemplate = requireTemplate(filter.paramTemplateId());
            minSi = parameterValidator.parseRangeBound(filterTemplate, filter.paramMin());
            maxSi = parameterValidator.parseRangeBound(filterTemplate, filter.paramMax());
        } else {
            filterTemplate = null;
            minSi = null;
            maxSi = null;
        }

        final ItemType itemTypeFilter = parseItemType(filter.itemType());

        Specification<Part> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (itemTypeFilter != null) {
                predicates.add(cb.equal(root.get("itemType"), itemTypeFilter));
            }
            if (filter.q() != null && !filter.q().isBlank()) {
                String pattern = "%" + filter.q().trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("ipn")), pattern),
                        cb.like(cb.lower(root.get("name")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("description"), "")), pattern)
                ));
            }

            if (filter.categoryId() != null) {
                if (filter.includeSubcategories() && subtreePrefix != null && query != null) {
                    Subquery<UUID> catSub = query.subquery(UUID.class);
                    Root<PartCategory> catRoot = catSub.from(PartCategory.class);
                    catSub.select(catRoot.get("id"))
                            .where(cb.isTrue(cb.function(
                                    "ltree_descendant",
                                    Boolean.class,
                                    catRoot.get("path"),
                                    cb.literal(subtreePrefix)
                            )));
                    predicates.add(root.get("categoryId").in(catSub));
                } else {
                    predicates.add(cb.equal(root.get("categoryId"), filter.categoryId()));
                }
            }

            if (filter.active() != null) {
                predicates.add(cb.equal(root.get("active"), filter.active()));
            }
            if (filter.assembly() != null) {
                predicates.add(cb.equal(root.get("assembly"), filter.assembly()));
            }
            if (filter.component() != null) {
                predicates.add(cb.equal(root.get("component"), filter.component()));
            }
            if (filter.trackable() != null) {
                predicates.add(cb.equal(root.get("trackable"), filter.trackable()));
            }
            if (filter.purchaseable() != null) {
                predicates.add(cb.equal(root.get("purchaseable"), filter.purchaseable()));
            }
            if (filter.salable() != null) {
                predicates.add(cb.equal(root.get("salable"), filter.salable()));
            }
            if (filter.virtual() != null) {
                predicates.add(cb.equal(root.get("virtual"), filter.virtual()));
            }
            if (filter.variantOfId() != null) {
                predicates.add(cb.equal(root.get("variantOfId"), filter.variantOfId()));
            }
            if (filter.revisionOfId() != null) {
                predicates.add(cb.equal(root.get("revisionOfId"), filter.revisionOfId()));
            }

            if (filterTemplate != null && query != null) {
                Subquery<UUID> paramSub = query.subquery(UUID.class);
                Root<PartParameter> paramRoot = paramSub.from(PartParameter.class);
                List<Predicate> paramPreds = new ArrayList<>();
                paramPreds.add(cb.equal(paramRoot.get("partId"), root.get("id")));
                paramPreds.add(cb.equal(paramRoot.get("templateId"), filterTemplate.getId()));
                if (minSi != null) {
                    paramPreds.add(cb.greaterThanOrEqualTo(paramRoot.get("valueNumeric"), minSi));
                }
                if (maxSi != null) {
                    paramPreds.add(cb.lessThanOrEqualTo(paramRoot.get("valueNumeric"), maxSi));
                }
                if (filter.paramValueText() != null && !filter.paramValueText().isBlank()) {
                    String textPat = "%" + filter.paramValueText().trim().toLowerCase(Locale.ROOT) + "%";
                    paramPreds.add(cb.like(cb.lower(paramRoot.get("valueText")), textPat));
                }
                paramSub.select(paramRoot.get("partId")).where(paramPreds.toArray(new Predicate[0]));
                predicates.add(cb.exists(paramSub));
            }

            if (Boolean.TRUE.equals(filter.lowStock()) && query != null) {
                predicates.add(cb.equal(root.get("itemType"), ItemType.GOODS));
                Subquery<UUID> anySummarySub = query.subquery(UUID.class);
                Root<com.ims.stock.domain.model.PartStockSummary> anySummaryRoot =
                        anySummarySub.from(com.ims.stock.domain.model.PartStockSummary.class);
                anySummarySub.select(anySummaryRoot.get("id"))
                        .where(cb.equal(anySummaryRoot.get("partId"), root.get("id")));

                Subquery<UUID> lowSummarySub = query.subquery(UUID.class);
                Root<com.ims.stock.domain.model.PartStockSummary> lowSummaryRoot =
                        lowSummarySub.from(com.ims.stock.domain.model.PartStockSummary.class);
                lowSummarySub.select(lowSummaryRoot.get("id"))
                        .where(
                                cb.equal(lowSummaryRoot.get("partId"), root.get("id")),
                                cb.or(
                                        cb.lessThanOrEqualTo(lowSummaryRoot.get("inStock"), BigDecimal.ZERO),
                                        cb.and(
                                                cb.greaterThan(root.get("minimumStock"), BigDecimal.ZERO),
                                                cb.lessThan(lowSummaryRoot.get("inStock"), root.get("minimumStock"))
                                        )
                                )
                        );
                predicates.add(cb.or(cb.not(cb.exists(anySummarySub)), cb.exists(lowSummarySub)));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Page<Part> page = partRepository.findAll(spec, pageable);
        return enrichPartsPage(page);
    }

    @Transactional(readOnly = true)
    public IpnAvailabilityView checkIpnAvailability(String ipn, String revision, UUID excludeId) {
        if (ipn == null || ipn.isBlank()) {
            return new IpnAvailabilityView(true, false, null, null, null);
        }
        String normalizedIpn = ipn.trim().toUpperCase(Locale.ROOT);
        if (!INTERNAL_SKU_PATTERN.matcher(normalizedIpn).matches()) {
            return new IpnAvailabilityView(true, false, null, null, null);
        }
        String normalizedRev = normalizeRevision(revision);
        return partRepository.findFirstByIpnIgnoreCaseAndRevisionIgnoreCase(normalizedIpn, normalizedRev)
                .filter(existing -> excludeId == null || !existing.getId().equals(excludeId))
                .map(existing -> new IpnAvailabilityView(false, true, existing.getId(), existing.getIpn(), existing.getName()))
                .orElseGet(() -> new IpnAvailabilityView(true, true, null, null, null));
    }

    @Transactional(readOnly = true)
    public PartView getPart(UUID id) {
        Part part = requirePart(id);
        return enrichSinglePart(part);
    }

    @Transactional
    public PartView createPart(CreatePartCommand cmd) {
        EntitlementFacade.requireWithinLimit(Feature.MAX_PARTS, partRepository.count());

        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new ValidationException("Part name is required");
        }

        String ipn = normalizeAndValidateIpn(cmd.ipn());
        String name = cmd.name().trim();
        String revision = normalizeRevision(cmd.revision());

        ItemType itemType = resolveItemType(cmd.itemType(), cmd.virtual(), ItemType.GOODS);
        boolean isService = itemType == ItemType.SERVICE;
        validateTypeSpecificFields(isService, cmd.purchaseable(), cmd.trackable(), cmd.serviceDurationMins(), cmd.serviceBufferMins());

        // Domain Rule: Categories with structural = true reject direct part assignments
        if (cmd.categoryId() != null) {
            PartCategory category = categoryService.requireCategory(cmd.categoryId());
            if (category.isStructural()) {
                throw new BusinessRuleException("STRUCTURAL_CATEGORY_FORBIDS_PARTS: Cannot assign a part directly to structural category '" + category.getName() + "'"
                );
            }
        }

        if (cmd.revisionOfId() != null) {
            requirePart(cmd.revisionOfId());
        }
        if (cmd.variantOfId() != null) {
            requirePart(cmd.variantOfId());
        }

        if (partRepository.existsByIpnAndRevision(ipn, revision)
                || partRepository.findFirstByIpnIgnoreCaseAndRevisionIgnoreCase(ipn, revision).isPresent()) {
            throw new ConflictException("A part with IPN '" + ipn + "' and revision '" + revision + "' already exists"
            );
        }

        Part part = new Part();
        part.setIpn(ipn);
        part.setName(name);
        part.setDescription(cmd.description());
        part.setCategoryId(cmd.categoryId());
        part.setRevision(revision);
        part.setRevisionOfId(cmd.revisionOfId());
        part.setVariantOfId(cmd.variantOfId());
        part.setUnit(cmd.unit() != null && !cmd.unit().isBlank() ? cmd.unit().trim() : (isService ? "service" : "pcs"));
        part.setMinimumStock(!isService && cmd.minimumStock() != null ? cmd.minimumStock() : BigDecimal.ZERO);
        part.setActive(cmd.active() != null ? cmd.active() : true);
        part.setLocked(Boolean.TRUE.equals(cmd.locked()));
        part.setAssembly(Boolean.TRUE.equals(cmd.assembly()));
        part.setComponent(!isService && (cmd.component() != null ? cmd.component() : true));
        part.setTrackable(Boolean.TRUE.equals(cmd.trackable()));
        part.setPurchaseable(!isService && (cmd.purchaseable() != null ? cmd.purchaseable() : true));
        part.setSalable(Boolean.TRUE.equals(cmd.salable()));
        part.setItemType(itemType);
        part.setServiceDurationMins(cmd.serviceDurationMins());
        part.setServiceBufferMins(cmd.serviceBufferMins() != null ? cmd.serviceBufferMins() : 0);
        if (cmd.metadata() != null) {
            part.setMetadata(new HashMap<>(cmd.metadata()));
        }

        Part saved = partRepository.saveAndFlush(part);
        auditRecorder.record(CatalogAuditEntry.createPart(toPartSnapshot(saved)));

        if (cmd.parameters() != null) {
            for (InitialParameterInput paramInput : cmd.parameters()) {
                if (paramInput.templateId() != null && paramInput.value() != null && !paramInput.value().isBlank()) {
                    upsertPartParameter(saved.getId(), new UpsertPartParameterCommand(paramInput.templateId(), paramInput.value()));
                }
            }
        }

        UUID tenantId = TenantContext.require();
        PartCreatedEvent event = new PartCreatedEvent(
                tenantId,
                saved.getId(),
                saved.getIpn(),
                saved.getName(),
                saved.getRevision(),
                saved.getVariantOfId(),
                Instant.now()
        );
        eventPublisher.publishEvent(event);
        Map<String, Object> outboxPayload = new LinkedHashMap<>();
        outboxPayload.put("partId", saved.getId().toString());
        outboxPayload.put("ipn", saved.getIpn());
        outboxPayload.put("name", saved.getName());
        outboxPayload.put("revision", saved.getRevision());
        if (saved.getVariantOfId() != null) {
            outboxPayload.put("variantOfId", saved.getVariantOfId().toString());
        }
        outboxWriter.enqueue(event.eventType(), event.aggregateType(), event.aggregateId(), outboxPayload);

        return enrichSinglePart(saved);
    }

    @Transactional
    public PartView updatePart(UUID id, UpdatePartCommand cmd) {
        Part part = requirePart(id);
        PartSnapshot before = toPartSnapshot(part);
        BigDecimal prevMinimumStock = part.getMinimumStock();
        boolean wasActive = part.isActive();

        if (part.isLocked() && (cmd.locked() == null || cmd.locked())) {
            throw new ConflictException("Part '" + part.getIpn() + "' is locked and cannot be modified until unlocked"
            );
        }

        ItemType nextType = resolveItemType(cmd.itemType(), cmd.virtual(), part.getItemType());
        boolean nextService = nextType == ItemType.SERVICE;
        validateTypeSpecificFields(nextService, cmd.purchaseable(), cmd.trackable(), cmd.serviceDurationMins(), cmd.serviceBufferMins());
        if (nextType != part.getItemType()) {
            requireTypeChangeAllowed(part, nextType);
        }

        if (cmd.categoryId() != null) {
            PartCategory category = categoryService.requireCategory(cmd.categoryId());
            if (category.isStructural()) {
                throw new BusinessRuleException("STRUCTURAL_CATEGORY_FORBIDS_PARTS: Cannot assign a part directly to structural category '" + category.getName() + "'"
                );
            }
            part.setCategoryId(cmd.categoryId());
        }

        String nextIpn = (cmd.ipn() != null && !cmd.ipn().isBlank())
                ? normalizeAndValidateIpn(cmd.ipn())
                : part.getIpn();
        String nextRev = (cmd.revision() != null && !cmd.revision().isBlank())
                ? normalizeRevision(cmd.revision())
                : part.getRevision();
        if ((!nextIpn.equals(part.getIpn()) || !nextRev.equals(part.getRevision()))
                && (partRepository.existsByIpnAndRevision(nextIpn, nextRev)
                || partRepository.findFirstByIpnIgnoreCaseAndRevisionIgnoreCase(nextIpn, nextRev)
                        .filter(existing -> !existing.getId().equals(part.getId()))
                        .isPresent())) {
            throw new ConflictException("A part with IPN '" + nextIpn + "' and revision '" + nextRev + "' already exists"
            );
        }

        part.setIpn(nextIpn);
        part.setRevision(nextRev);
        if (cmd.name() != null && !cmd.name().isBlank()) {
            part.setName(cmd.name().trim());
        }
        if (cmd.description() != null) {
            part.setDescription(cmd.description());
        }
        if (cmd.revisionOfId() != null) {
            requirePart(cmd.revisionOfId());
            part.setRevisionOfId(cmd.revisionOfId());
        }
        if (cmd.variantOfId() != null) {
            requirePart(cmd.variantOfId());
            part.setVariantOfId(cmd.variantOfId());
        }
        if (cmd.unit() != null && !cmd.unit().isBlank()) {
            part.setUnit(cmd.unit().trim());
        }
        if (cmd.minimumStock() != null) {
            if (cmd.minimumStock().compareTo(BigDecimal.ZERO) < 0) {
                throw new ValidationException("minimumStock must be >= 0");
            }
            part.setMinimumStock(cmd.minimumStock());
        }
        if (cmd.active() != null) {
            part.setActive(cmd.active());
        }
        if (cmd.locked() != null) {
            part.setLocked(cmd.locked());
        }
        if (cmd.assembly() != null) {
            part.setAssembly(cmd.assembly());
        }
        if (cmd.component() != null) {
            part.setComponent(cmd.component());
        }
        if (cmd.trackable() != null) {
            part.setTrackable(cmd.trackable());
        }
        if (cmd.purchaseable() != null) {
            part.setPurchaseable(cmd.purchaseable());
        }
        if (cmd.salable() != null) {
            part.setSalable(cmd.salable());
        }
        part.setItemType(nextType);
        if (cmd.serviceDurationMins() != null) {
            part.setServiceDurationMins(cmd.serviceDurationMins());
        }
        if (cmd.serviceBufferMins() != null) {
            part.setServiceBufferMins(cmd.serviceBufferMins());
        }
        if (nextService) {
            part.setPurchaseable(false);
            part.setTrackable(false);
            part.setComponent(false);
            part.setMinimumStock(BigDecimal.ZERO);
        }
        if (cmd.metadata() != null) {
            part.setMetadata(new HashMap<>(cmd.metadata()));
        }

        Part saved = partRepository.saveAndFlush(part);
        auditRecorder.record(CatalogAuditEntry.editPart(before, toPartSnapshot(saved)));
        enqueueThresholdAlertIfCrossed(saved, prevMinimumStock, wasActive);
        return enrichSinglePart(saved);
    }

    private static ItemType parseItemType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ItemType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("itemType must be GOODS or SERVICE");
        }
    }

    /** Resolves the type from itemType, falling back to the legacy virtual flag, then to the given default. */
    private static ItemType resolveItemType(String rawItemType, Boolean virtual, ItemType fallback) {
        ItemType explicit = parseItemType(rawItemType);
        ItemType legacy = virtual == null ? null : (virtual ? ItemType.SERVICE : ItemType.GOODS);
        if (explicit != null && legacy != null && explicit != legacy) {
            throw new ValidationException("itemType " + explicit + " conflicts with virtual = " + virtual);
        }
        if (explicit != null) {
            return explicit;
        }
        return legacy != null ? legacy : fallback;
    }

    private static void validateTypeSpecificFields(
            boolean service, Boolean purchaseable, Boolean trackable, Integer durationMins, Integer bufferMins
    ) {
        if (service) {
            if (Boolean.TRUE.equals(purchaseable)) {
                throw new BusinessRuleException("VIRTUAL_PART_CANNOT_BE_PURCHASEABLE: Services cannot be marked as purchaseable");
            }
            if (Boolean.TRUE.equals(trackable)) {
                throw new BusinessRuleException("SERVICE_CANNOT_BE_TRACKABLE: Services cannot use serial number tracking");
            }
        } else if (durationMins != null || (bufferMins != null && bufferMins > 0)) {
            throw new ValidationException("Service duration and buffer apply only to items of type SERVICE");
        }
    }

    private void requireTypeChangeAllowed(Part part, ItemType nextType) {
        if (nextType == ItemType.GOODS) {
            throw new BusinessRuleException("SERVICE_CANNOT_BECOME_GOODS: '" + part.getIpn()
                    + "' is a service and cannot be converted to goods; create a new item instead");
        }
        if (stockReadPort.hasOpenStockActivity(part.getId())) {
            throw new BusinessRuleException("ITEM_HAS_STOCK_ACTIVITY: '" + part.getIpn()
                    + "' has stock, allocations, or open orders and cannot be converted to a service");
        }
        // Pending orders are not yet counted as on order, but could no longer be received once the item is a service.
        if (partPurchaseUsagePort.hasUnreceivedPurchaseLines(part.getId())) {
            throw new BusinessRuleException("ITEM_HAS_OPEN_PURCHASE_ORDERS: '" + part.getIpn()
                    + "' is on a purchase order that has not been fully received and cannot be converted to a service");
        }
        if (!bomItemRepository.findBySubPartIdOrderByCreatedAtAsc(part.getId()).isEmpty()) {
            throw new BusinessRuleException("ITEM_USED_IN_BOM: '" + part.getIpn()
                    + "' is used in a bill of materials and cannot be converted to a service");
        }
    }

    private void enqueueThresholdAlertIfCrossed(Part saved, BigDecimal prevMinimumStock, boolean wasActive) {
        BigDecimal min = saved.getMinimumStock();
        if (!saved.isActive() || min == null || min.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        boolean thresholdRaisedOrActivated = !wasActive
                || prevMinimumStock == null
                || min.compareTo(prevMinimumStock) > 0;
        if (thresholdRaisedOrActivated) {
            eventPublisher.publishEvent(new PartThresholdUpdatedEvent(
                    saved.getId(),
                    saved.getIpn(),
                    saved.getName(),
                    saved.getUnit(),
                    min,
                    saved.isActive()
            ));
        }
    }

    @Transactional
    public void deletePart(UUID id) {
        Part part = requirePart(id);
        PartSnapshot snap = toPartSnapshot(part);
        partRepository.delete(part);
        auditRecorder.record(CatalogAuditEntry.deletePart(snap));
    }

    @Transactional(readOnly = true)
    public List<Part> findPartsByIds(Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return partRepository.findAllById(ids);
    }

    @Transactional(readOnly = true)
    public Page<PartView> listVariants(UUID templatePartId, Pageable pageable) {
        requirePart(templatePartId);
        return enrichPartsPage(partRepository.findByVariantOfIdOrderByIpnAsc(templatePartId, pageable));
    }

    @Transactional(readOnly = true)
    public List<PartView> listRevisions(UUID partId) {
        Part part = requirePart(partId);
        UUID rootId = part.getRevisionOfId() != null ? part.getRevisionOfId() : part.getId();
        List<Part> list = new ArrayList<>();
        partRepository.findById(rootId).ifPresent(list::add);
        list.addAll(partRepository.findByRevisionOfIdOrderByRevisionAsc(rootId));
        return enrichPartsList(list);
    }

    @Transactional(readOnly = true)
    public long countParts() {
        return partRepository.count();
    }

    @Transactional(readOnly = true)
    public Optional<Part> findFirstPartByIpn(String ipn) {
        if (ipn == null || ipn.isBlank()) {
            return Optional.empty();
        }
        String trimmed = ipn.trim();
        Optional<Part> direct = partRepository.findFirstByIpnIgnoreCaseOrderByRevisionAsc(trimmed.toUpperCase(Locale.ROOT));
        if (direct.isPresent()) {
            return direct;
        }
        List<Part> legacyMatches = partRepository.findByLegacyIpnIgnoreCase(trimmed, PageRequest.of(0, 2));
        return legacyMatches.size() == 1 ? Optional.of(legacyMatches.getFirst()) : Optional.empty();
    }

    @Transactional(readOnly = true)
    public List<Part> searchPartsByKeyword(String q, int limit) {
        if (q == null || q.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.clamp(limit, 1, 100);
        return partRepository.searchByKeyword(q.trim(), PageRequest.of(0, safeLimit));
    }

    @Transactional(readOnly = true)
    public List<PartCategory> searchCategoriesByKeyword(String q, int limit) {
        if (q == null || q.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.clamp(limit, 1, 100);
        return categoryRepository.searchByKeyword(q.trim(), PageRequest.of(0, safeLimit));
    }

    // =========================================================================
    // Parameter Templates & Typed Part Parameters
    // =========================================================================

    @Transactional(readOnly = true)
    public List<ParameterTemplateView> listParameterTemplates(UUID categoryId) {
        List<ParameterTemplate> templates = categoryId != null
                ? templateRepository.findByDefaultCategoryIdOrderByNameAsc(categoryId)
                : templateRepository.findAllByOrderByNameAsc();

        List<UUID> categoryIds = templates.stream()
                .map(ParameterTemplate::getDefaultCategoryId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        Map<UUID, String> categoryPaths = new HashMap<>();
        if (!categoryIds.isEmpty()) {
            for (PartCategory c : categoryRepository.findAllById(categoryIds)) {
                categoryPaths.put(c.getId(), c.getPathString());
            }
        }

        return templates.stream()
                .map(t -> new ParameterTemplateView(
                        t.getId(),
                        t.getName(),
                        t.getUnits(),
                        t.getDescription(),
                        t.getChoices(),
                        t.isCheckbox(),
                        t.getDefaultCategoryId(),
                        t.getDefaultCategoryId() != null ? categoryPaths.get(t.getDefaultCategoryId()) : null,
                        t.getCreatedAt()
                ))
                .toList();
    }

    @Transactional
    public ParameterTemplateView createParameterTemplate(CreateParameterTemplateCommand cmd) {
        if (cmd.name() == null || cmd.name().isBlank()) {
            throw new ValidationException("Parameter template name is required");
        }
        String name = cmd.name().trim();
        if (templateRepository.existsByNameIgnoreCase(name)) {
            throw new ConflictException("Parameter template '" + name + "' already exists");
        }
        parameterValidator.validateTemplateUnits(cmd.units());

        String catPath = null;
        if (cmd.defaultCategoryId() != null) {
            PartCategory cat = categoryService.requireCategory(cmd.defaultCategoryId());
            catPath = cat.getPathString();
        }

        ParameterTemplate template = new ParameterTemplate();
        template.setName(name);
        template.setUnits(cmd.units() != null && !cmd.units().isBlank() ? cmd.units().trim() : null);
        template.setDescription(cmd.description());
        template.setChoices(cmd.choices() != null && !cmd.choices().isBlank() ? cmd.choices().trim() : null);
        template.setCheckbox(Boolean.TRUE.equals(cmd.checkbox()));
        template.setDefaultCategoryId(cmd.defaultCategoryId());

        ParameterTemplate saved = templateRepository.saveAndFlush(template);
        auditRecorder.record(CatalogAuditEntry.createParameterTemplate(toTemplateSnapshot(saved)));
        return new ParameterTemplateView(
                saved.getId(),
                saved.getName(),
                saved.getUnits(),
                saved.getDescription(),
                saved.getChoices(),
                saved.isCheckbox(),
                saved.getDefaultCategoryId(),
                catPath,
                saved.getCreatedAt()
        );
    }

    @Transactional
    public void deleteParameterTemplate(UUID id) {
        ParameterTemplate template = requireTemplate(id);
        ParameterTemplateSnapshot snap = toTemplateSnapshot(template);
        templateRepository.delete(template);
        auditRecorder.record(CatalogAuditEntry.deleteParameterTemplate(snap));
    }

    @Transactional(readOnly = true)
    public List<PartParameterView> listPartParameters(UUID partId) {
        requirePart(partId);
        List<PartParameter> params = parameterRepository.findByPartIdOrderByCreatedAtAsc(partId);
        List<UUID> templateIds = params.stream().map(PartParameter::getTemplateId).distinct().toList();
        Map<UUID, ParameterTemplate> templatesById = new HashMap<>();
        if (!templateIds.isEmpty()) {
            for (ParameterTemplate t : templateRepository.findAllById(templateIds)) {
                templatesById.put(t.getId(), t);
            }
        }
        return params.stream()
                .map(p -> toParameterView(p, templatesById.get(p.getTemplateId())))
                .toList();
    }

    @Transactional
    public PartParameterView upsertPartParameter(UUID partId, UpsertPartParameterCommand cmd) {
        Part part = requirePart(partId);
        if (part.isLocked()) {
            throw new ConflictException("Part is locked and parameters cannot be modified");
        }
        ParameterTemplate template;
        if (cmd.templateId() != null) {
            template = requireTemplate(cmd.templateId());
        } else if (cmd.name() != null && !cmd.name().isBlank()) {
            String trimmedName = cmd.name().trim();
            template = templateRepository.findByNameIgnoreCase(trimmedName)
                    .orElseGet(() -> {
                        ParameterTemplate created = new ParameterTemplate();
                        created.setName(trimmedName);
                        return templateRepository.saveAndFlush(created);
                    });
        } else {
            throw new ValidationException("Either templateId or specification name is required");
        }
        PartParameterValidator.ValidatedParameter validated = parameterValidator.validateAndNormalize(template, cmd.value());

        PartParameter existingParam = parameterRepository.findByPartIdAndTemplateId(partId, template.getId()).orElse(null);
        PartParameterSnapshot beforeParam = existingParam != null ? toParamSnapshot(existingParam, part.getIpn(), template.getName()) : null;
        PartParameter param = existingParam != null ? existingParam : new PartParameter();
        if (existingParam == null) {
            param.setPartId(partId);
            param.setTemplateId(template.getId());
        }

        param.setValueText(validated.normalizedText());
        param.setValueNumeric(validated.numericValue());
        PartParameter saved = parameterRepository.saveAndFlush(param);
        auditRecorder.record(CatalogAuditEntry.upsertPartParameter(beforeParam, toParamSnapshot(saved, part.getIpn(), template.getName())));
        return toParameterView(saved, template);
    }

    @Transactional
    public void deletePartParameter(UUID partId, UUID parameterId) {
        Part part = requirePart(partId);
        if (part.isLocked()) {
            throw new ConflictException("Part is locked and parameters cannot be modified");
        }
        PartParameter param = parameterRepository.findById(parameterId)
                .filter(p -> p.getPartId().equals(partId))
                .orElseThrow(() -> new ResourceNotFoundException("Part parameter not found"));
        String tplName = templateRepository.findById(param.getTemplateId()).map(ParameterTemplate::getName).orElse("");
        PartParameterSnapshot snap = toParamSnapshot(param, part.getIpn(), tplName);
        parameterRepository.delete(param);
        auditRecorder.record(CatalogAuditEntry.deletePartParameter(snap));
    }

    private PartSnapshot toPartSnapshot(Part p) {
        String catName = p.getCategoryId() != null
                ? categoryRepository.findById(p.getCategoryId()).map(PartCategory::getPathString).orElse(null)
                : null;
        return toPartSnapshot(p, catName);
    }

    static PartSnapshot toPartSnapshot(Part p, String catName) {
        return new PartSnapshot(
                p.getId(), p.getIpn(), p.getRevision(), p.getName(), p.getDescription(),
                p.getCategoryId(), catName, p.getUnit(), p.getMinimumStock(),
                p.isActive(), p.isAssembly(), p.isComponent(), p.isTrackable(),
                p.isPurchaseable(), p.isSalable(), p.isVirtual(), null, null,
                p.getItemType().name(), p.getServiceDurationMins(), p.getServiceBufferMins()
        );
    }

    private ParameterTemplateSnapshot toTemplateSnapshot(ParameterTemplate t) {
        return new ParameterTemplateSnapshot(
                t.getId(), t.getName(), t.getUnits(), t.getDescription(),
                t.isCheckbox(), t.getChoices(), t.getDefaultCategoryId()
        );
    }

    private PartParameterSnapshot toParamSnapshot(PartParameter p, String partIpn, String templateName) {
        return new PartParameterSnapshot(
                p.getId(), p.getPartId(), partIpn, p.getTemplateId(), templateName,
                p.getValueText(), p.getValueNumeric() != null ? BigDecimal.valueOf(p.getValueNumeric()) : null
        );
    }

    // =========================================================================
    // Bulk CSV / XLSX Importers & Exporters (Phase 0 Framework Integration)
    // =========================================================================

    @Transactional(readOnly = true)
    public List<ImportModels.RowValidationError> validatePartImportRow(Map<String, String> mappedRow) {
        List<ImportModels.RowValidationError> errors = new ArrayList<>();
        String ipn = mappedRow.getOrDefault("ipn", "").trim();
        String name = mappedRow.getOrDefault("name", "").trim();
        boolean purchaseable = Boolean.parseBoolean(mappedRow.getOrDefault("purchaseable", "").trim());
        boolean trackable = Boolean.parseBoolean(mappedRow.getOrDefault("trackable", "").trim());
        ItemType itemType = null;
        try {
            itemType = importedItemType(mappedRow);
        } catch (ValidationException ex) {
            errors.add(new ImportModels.RowValidationError(0, "itemType", ex.getMessage()));
        }
        boolean service = itemType == ItemType.SERVICE;
        validateImportedMinutes(mappedRow, "serviceDurationMins", 5, 1440, errors);
        validateImportedMinutes(mappedRow, "serviceBufferMins", 0, 240, errors);
        if (itemType == ItemType.GOODS && !mappedRow.getOrDefault("serviceDurationMins", "").isBlank()) {
            errors.add(new ImportModels.RowValidationError(0, "serviceDurationMins", "Duration applies only to services"));
        }

        if (ipn.isEmpty()) {
            errors.add(new ImportModels.RowValidationError(0, "ipn", "IPN is required"));
        } else if (!INTERNAL_SKU_PATTERN.matcher(ipn.toUpperCase(Locale.ROOT)).matches()) {
            errors.add(new ImportModels.RowValidationError(0, "ipn", "SKU must match 1–3 letters, hyphen, and 3 digits (e.g. EL-001)"));
        }
        if (name.isEmpty()) {
            errors.add(new ImportModels.RowValidationError(0, "name", "Part name is required"));
        }
        if (service && purchaseable) {
            errors.add(new ImportModels.RowValidationError(0, "purchaseable", "Services cannot be purchaseable"));
        }
        if (service && trackable) {
            errors.add(new ImportModels.RowValidationError(0, "trackable", "Services cannot use serial number tracking"));
        }
        String categoryIdStr = mappedRow.getOrDefault("categoryId", "").trim();
        if (!categoryIdStr.isEmpty()) {
            try {
                UUID catId = UUID.fromString(categoryIdStr);
                Optional<PartCategory> catOpt = categoryRepository.findById(catId);
                if (catOpt.isEmpty()) {
                    errors.add(new ImportModels.RowValidationError(0, "categoryId", "Category not found: " + categoryIdStr));
                } else if (catOpt.get().isStructural()) {
                    errors.add(new ImportModels.RowValidationError(0, "categoryId", "Cannot assign part to structural category"));
                }
            } catch (IllegalArgumentException e) {
                errors.add(new ImportModels.RowValidationError(0, "categoryId", "Invalid category UUID: " + categoryIdStr));
            }
        }
        return errors;
    }

    /** Returns null when the row states neither itemType nor virtual. */
    private static ItemType importedItemType(Map<String, String> row) {
        String virtualStr = row.getOrDefault("virtual", "").trim();
        Boolean virtual = virtualStr.isEmpty() ? null : Boolean.valueOf(virtualStr);
        return resolveItemType(row.get("itemType"), virtual, null);
    }

    private static void validateImportedMinutes(
            Map<String, String> row, String field, int min, int max, List<ImportModels.RowValidationError> errors
    ) {
        String raw = row.getOrDefault(field, "").trim();
        if (raw.isEmpty()) {
            return;
        }
        try {
            int value = Integer.parseInt(raw);
            if (value < min || value > max) {
                errors.add(new ImportModels.RowValidationError(0, field, field + " must be between " + min + " and " + max));
            }
        } catch (NumberFormatException ex) {
            errors.add(new ImportModels.RowValidationError(0, field, field + " must be a whole number of minutes"));
        }
    }

    private static Integer importedMinutes(Map<String, String> row, String field) {
        String raw = row.getOrDefault(field, "").trim();
        return raw.isEmpty() ? null : Integer.valueOf(raw);
    }

    @Transactional
    public boolean commitImportedPartRow(Map<String, String> mappedRow) {
        String rawIpn = mappedRow.getOrDefault("ipn", "").trim();
        String name = mappedRow.getOrDefault("name", "").trim();
        if (rawIpn.isEmpty() || name.isEmpty()) {
            return false;
        }
        String ipn = normalizeAndValidateIpn(rawIpn);
        String revision = normalizeRevision(mappedRow.getOrDefault("revision", "A"));
        String description = mappedRow.getOrDefault("description", "").trim();
        Optional<Part> existing = partRepository.findFirstByIpnIgnoreCaseAndRevisionIgnoreCase(ipn, revision);
        // A row that does not state a type keeps the type of an existing item; new items default to goods.
        ItemType statedType = importedItemType(mappedRow);
        ItemType itemType = statedType != null ? statedType : existing.map(Part::getItemType).orElse(ItemType.GOODS);
        boolean service = itemType == ItemType.SERVICE;
        String unit = mappedRow.getOrDefault("unit", "").trim();
        if (unit.isEmpty()) {
            unit = service ? "service" : "pcs";
        }
        BigDecimal minStock = BigDecimal.ZERO;
        String minStockStr = mappedRow.getOrDefault("minimumStock", "0").trim();
        if (!minStockStr.isEmpty()) {
            try {
                minStock = new BigDecimal(minStockStr);
            } catch (NumberFormatException ignored) {
            }
        }

        UUID categoryId = null;
        String categoryIdStr = mappedRow.getOrDefault("categoryId", "").trim();
        if (!categoryIdStr.isEmpty()) {
            categoryId = UUID.fromString(categoryIdStr);
        } else {
            String categoryName = mappedRow.getOrDefault("category", "").trim();
            if (!categoryName.isEmpty()) {
                List<PartCategory> matches = categoryRepository.searchByKeyword(categoryName, PageRequest.of(0, 20));
                Optional<PartCategory> nonStructural = matches.stream()
                        .filter(c -> !c.isStructural() && (c.getName().equalsIgnoreCase(categoryName) || c.getPathString().equalsIgnoreCase(categoryName)))
                        .findFirst();
                if (nonStructural.isPresent()) {
                    categoryId = nonStructural.get().getId();
                }
            }
        }

        String purchaseableStr = mappedRow.getOrDefault("purchaseable", "").trim();
        boolean purchaseable = purchaseableStr.isEmpty() ? !service : Boolean.parseBoolean(purchaseableStr);
        boolean assembly = Boolean.parseBoolean(mappedRow.getOrDefault("assembly", "false").trim());
        String componentStr = mappedRow.getOrDefault("component", "").trim();
        boolean component = componentStr.isEmpty() || Boolean.parseBoolean(componentStr);
        boolean trackable = Boolean.parseBoolean(mappedRow.getOrDefault("trackable", "false").trim());
        String salableStr = mappedRow.getOrDefault("salable", "").trim();
        boolean salable = salableStr.isEmpty() ? service : Boolean.parseBoolean(salableStr);
        Integer durationMins = importedMinutes(mappedRow, "serviceDurationMins");
        Integer bufferMins = importedMinutes(mappedRow, "serviceBufferMins");

        if (existing.isPresent()) {
            updatePart(existing.get().getId(), new UpdatePartCommand(
                    ipn, name, description, categoryId, revision, null, null,
                    unit, minStock, true, null, assembly, component, trackable, purchaseable, salable, null, null,
                    itemType.name(), durationMins, bufferMins
            ));
        } else {
            createPart(new CreatePartCommand(
                    ipn, name, description, categoryId, revision, null, null,
                    unit, minStock, true, false, assembly, component, trackable, purchaseable, salable, null, null, null,
                    itemType.name(), durationMins, bufferMins
            ));
        }
        return true;
    }

    @Transactional
    public boolean commitImportedPartParameterRow(Map<String, String> mappedRow) {
        String rawIpn = mappedRow.getOrDefault("ipn", "").trim();
        final String revision = normalizeRevision(mappedRow.getOrDefault("revision", "A"));
        String templateName = mappedRow.getOrDefault("templateName", "").trim();
        String value = mappedRow.getOrDefault("value", "").trim();
        if (rawIpn.isEmpty() || templateName.isEmpty() || value.isEmpty()) {
            return false;
        }
        String ipn = rawIpn.toUpperCase(Locale.ROOT);
        Part part = partRepository.findFirstByIpnIgnoreCaseAndRevisionIgnoreCase(ipn, revision)
                .or(() -> {
                    List<Part> legacy = partRepository.findByLegacyIpnAndRevisionIgnoreCase(rawIpn, revision, PageRequest.of(0, 2));
                    return legacy.size() == 1 ? Optional.of(legacy.getFirst()) : Optional.empty();
                })
                .orElseThrow(() -> new ResourceNotFoundException("Part not found for IPN " + ipn + " rev " + revision));
        ParameterTemplate template = templateRepository.findByNameIgnoreCase(templateName)
                .orElseThrow(() -> new ResourceNotFoundException("Parameter template not found: " + templateName));
        upsertPartParameter(part.getId(), new UpsertPartParameterCommand(template.getId(), value));
        return true;
    }

    @Transactional(readOnly = true)
    @RequiresFeature(Feature.IMPORT_EXPORT)
    public byte[] exportParts(String format) {
        Map<UUID, PartCategory> categoriesById = new HashMap<>();
        for (PartCategory c : categoryRepository.findAllByOrderByPathStringAsc()) {
            categoriesById.put(c.getId(), c);
        }

        List<String> headers = List.of(
                "ipn", "revision", "name", "description", "category", "unit", "minimumStock",
                "active", "assembly", "component", "trackable", "purchaseable", "salable", "virtual",
                "itemType", "serviceDurationMins", "serviceBufferMins"
        );
        List<List<String>> rows = new ArrayList<>();
        int pageNum = 0;
        final int batchSize = 500;
        Page<Part> batch;
        do {
            batch = partRepository.findAll(PageRequest.of(pageNum, batchSize, Sort.by(Sort.Direction.ASC, "ipn")));
            for (Part p : batch.getContent()) {
                PartCategory cat = p.getCategoryId() != null ? categoriesById.get(p.getCategoryId()) : null;
                rows.add(List.of(
                        p.getIpn(),
                        p.getRevision(),
                        p.getName(),
                        p.getDescription() != null ? p.getDescription() : "",
                        cat != null ? cat.getPathString() : "",
                        p.getUnit(),
                        p.getMinimumStock().toPlainString(),
                        String.valueOf(p.isActive()),
                        String.valueOf(p.isAssembly()),
                        String.valueOf(p.isComponent()),
                        String.valueOf(p.isTrackable()),
                        String.valueOf(p.isPurchaseable()),
                        String.valueOf(p.isSalable()),
                        String.valueOf(p.isVirtual()),
                        p.getItemType().name(),
                        p.getServiceDurationMins() != null ? p.getServiceDurationMins().toString() : "",
                        p.isService() ? String.valueOf(p.getServiceBufferMins()) : ""
                ));
            }
            pageNum++;
        } while (batch.hasNext());

        if ("xlsx".equalsIgnoreCase(format)) {
            return tabularExportPort.exportXlsx("Parts", headers, rows, "Part");
        }
        return tabularExportPort.exportCsv(headers, rows, "Part");
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    @Transactional(readOnly = true)
    public Part requirePart(UUID id) {
        return partRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Part not found: " + id));
    }

    @Transactional(readOnly = true)
    public ParameterTemplate requireTemplate(UUID id) {
        return templateRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Parameter template not found: " + id));
    }

    private Page<PartView> enrichPartsPage(Page<Part> page) {
        List<Part> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(p -> toPartView(p, null, List.of()));
        }
        Map<UUID, PartView> enrichedById = new HashMap<>(content.size());
        for (PartView view : enrichPartsList(content)) {
            enrichedById.put(view.id(), view);
        }
        return page.map(p -> enrichedById.get(p.getId()));
    }

    private List<PartView> enrichPartsList(List<Part> content) {
        if (content.isEmpty()) {
            return List.of();
        }
        List<UUID> categoryIds = content.stream()
                .map(Part::getCategoryId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        Map<UUID, PartCategory> categoriesById = new HashMap<>();
        if (!categoryIds.isEmpty()) {
            for (PartCategory c : categoryRepository.findAllById(categoryIds)) {
                categoriesById.put(c.getId(), c);
            }
        }

        Collection<UUID> partIds = content.stream().map(Part::getId).toList();
        List<PartParameter> allParams = parameterRepository.findByPartIdIn(partIds);
        List<UUID> templateIds = allParams.stream().map(PartParameter::getTemplateId).distinct().toList();
        Map<UUID, ParameterTemplate> templatesById = new HashMap<>();
        if (!templateIds.isEmpty()) {
            for (ParameterTemplate t : templateRepository.findAllById(templateIds)) {
                templatesById.put(t.getId(), t);
            }
        }

        Map<UUID, List<PartParameterView>> paramsByPartId = new HashMap<>();
        for (PartParameter pp : allParams) {
            paramsByPartId.computeIfAbsent(pp.getPartId(), k -> new ArrayList<>())
                    .add(toParameterView(pp, templatesById.get(pp.getTemplateId())));
        }

        return content.stream()
                .map(p -> toPartView(
                        p,
                        p.getCategoryId() != null ? categoriesById.get(p.getCategoryId()) : null,
                        paramsByPartId.getOrDefault(p.getId(), List.of())
                ))
                .toList();
    }

    private PartView enrichSinglePart(Part part) {
        PartCategory cat = part.getCategoryId() != null
                ? categoryRepository.findById(part.getCategoryId()).orElse(null)
                : null;
        List<PartParameter> rawParams = parameterRepository.findByPartIdOrderByCreatedAtAsc(part.getId());
        List<UUID> templateIds = rawParams.stream().map(PartParameter::getTemplateId).distinct().toList();
        Map<UUID, ParameterTemplate> templatesById = new HashMap<>();
        if (!templateIds.isEmpty()) {
            for (ParameterTemplate t : templateRepository.findAllById(templateIds)) {
                templatesById.put(t.getId(), t);
            }
        }
        List<PartParameterView> params = rawParams.stream()
                .map(p -> toParameterView(p, templatesById.get(p.getTemplateId())))
                .toList();
        return toPartView(part, cat, params);
    }

    private PartView toPartView(Part p, PartCategory cat, List<PartParameterView> params) {
        return new PartView(
                p.getId(),
                p.getIpn(),
                p.getName(),
                p.getDescription(),
                p.getCategoryId(),
                cat != null ? cat.getName() : null,
                cat != null ? cat.getPathString() : null,
                p.getRevision(),
                p.getRevisionOfId(),
                p.getVariantOfId(),
                p.getUnit(),
                p.getMinimumStock(),
                p.isActive(),
                p.isLocked(),
                p.isAssembly(),
                p.isComponent(),
                p.isTrackable(),
                p.isPurchaseable(),
                p.isSalable(),
                p.isVirtual(),
                p.getMetadata(),
                params,
                p.getCreatedAt(),
                p.getUpdatedAt(),
                p.getItemType().name(),
                p.getServiceDurationMins(),
                p.getServiceBufferMins()
        );
    }

    private PartParameterView toParameterView(PartParameter pp, ParameterTemplate t) {
        return new PartParameterView(
                pp.getId(),
                pp.getPartId(),
                pp.getTemplateId(),
                t != null ? t.getName() : "Unknown",
                t != null ? t.getUnits() : null,
                t != null && t.isCheckbox(),
                pp.getValueText(),
                pp.getValueNumeric(),
                pp.getUpdatedAt()
        );
    }
}
