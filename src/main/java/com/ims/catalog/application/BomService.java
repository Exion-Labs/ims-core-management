package com.ims.catalog.application;

import com.ims.catalog.domain.model.*;
import com.ims.catalog.domain.service.PartParameterValidator;
import com.ims.catalog.infrastructure.persistence.*;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.CatalogAuditEntry;
import com.ims.common.audit.snapshot.CatalogSnapshots.BomItemSnapshot;
import com.ims.common.audit.snapshot.CatalogSnapshots.BomSubstituteSnapshot;
import com.ims.shared.exception.*;

import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

@Service
@RequiresFeature(Feature.MANUFACTURING)
public class BomService {

    public record BomSubstituteView(
            UUID id,
            UUID bomItemId,
            UUID partId,
            String partIpn,
            String partName
    ) {}

    public record BomItemView(
            UUID id,
            UUID partId,
            UUID subPartId,
            String subPartIpn,
            String subPartName,
            String subPartUnit,
            boolean subPartAssembly,
            boolean subPartTrackable,
            BigDecimal quantity,
            String reference,
            boolean optional,
            boolean consumable,
            boolean allowVariants,
            boolean inherited,
            String notes,
            List<BomSubstituteView> substitutes,
            Instant createdAt
    ) {}

    public record AddBomItemCommand(
            UUID subPartId,
            BigDecimal quantity,
            String reference,
            Boolean optional,
            Boolean consumable,
            Boolean allowVariants,
            Boolean inherited,
            String notes
    ) {}

    private final BomItemRepository bomItemRepository;
    private final BomItemSubstituteRepository substituteRepository;
    private final PartService partService;
    private final AuditRecorder auditRecorder;

    public BomService(
            BomItemRepository bomItemRepository,
            BomItemSubstituteRepository substituteRepository,
            PartService partService,
            AuditRecorder auditRecorder
    ) {
        this.bomItemRepository = bomItemRepository;
        this.substituteRepository = substituteRepository;
        this.partService = partService;
        this.auditRecorder = auditRecorder;
    }

    @Transactional(readOnly = true)
    public Page<BomItemView> listBomItems(UUID partId, Pageable pageable) {
        partService.requirePart(partId);
        Page<BomItem> page = bomItemRepository.findByPartIdOrderByCreatedAtAsc(partId, pageable);
        List<BomItem> items = page.getContent();
        if (items.isEmpty()) {
            return page.map(this::toView);
        }
        List<UUID> bomIds = items.stream().map(BomItem::getId).toList();
        List<BomItemSubstitute> allSubs = substituteRepository.findByBomItemIdInOrderByCreatedAtAsc(bomIds);

        Set<UUID> partIds = new HashSet<>();
        for (BomItem i : items) {
            partIds.add(i.getSubPartId());
        }
        for (BomItemSubstitute s : allSubs) {
            partIds.add(s.getPartId());
        }
        Map<UUID, Part> partsById = new java.util.HashMap<>();
        for (Part p : partService.findPartsByIds(partIds)) {
            partsById.put(p.getId(), p);
        }

        Map<UUID, List<BomSubstituteView>> subsByBomId = new java.util.HashMap<>();
        for (BomItemSubstitute s : allSubs) {
            Part sp = partsById.get(s.getPartId());
            if (sp != null) {
                subsByBomId.computeIfAbsent(s.getBomItemId(), k -> new ArrayList<>())
                        .add(new BomSubstituteView(s.getId(), s.getBomItemId(), sp.getId(), sp.getIpn(), sp.getName()));
            }
        }

        return page.map(item -> {
            Part sub = partsById.get(item.getSubPartId());
            return new BomItemView(
                    item.getId(),
                    item.getPartId(),
                    item.getSubPartId(),
                    sub != null ? sub.getIpn() : "",
                    sub != null ? sub.getName() : "",
                    sub != null ? sub.getUnit() : "pcs",
                    sub != null && sub.isAssembly(),
                    sub != null && sub.isTrackable(),
                    item.getQuantity(),
                    item.getReference(),
                    item.isOptional(),
                    item.isConsumable(),
                    item.isAllowVariants(),
                    item.isInherited(),
                    item.getNotes(),
                    subsByBomId.getOrDefault(item.getId(), List.of()),
                    item.getCreatedAt()
            );
        });
    }

    @Transactional(readOnly = true)
    public Page<BomItemView> listWhereUsed(UUID subPartId, Pageable pageable) {
        partService.requirePart(subPartId);
        Page<BomItem> page = bomItemRepository.findBySubPartIdOrderByCreatedAtAsc(subPartId, pageable);
        List<BomItem> items = page.getContent();
        if (items.isEmpty()) {
            return page.map(item -> new BomItemView(
                    item.getId(), item.getPartId(), item.getSubPartId(), "", "", "pcs",
                    false, false, item.getQuantity(), item.getReference(), item.isOptional(),
                    item.isConsumable(), item.isAllowVariants(), item.isInherited(), item.getNotes(),
                    List.of(), item.getCreatedAt()
            ));
        }
        List<UUID> parentIds = items.stream().map(BomItem::getPartId).distinct().toList();
        Map<UUID, Part> parentsById = new java.util.HashMap<>();
        for (Part p : partService.findPartsByIds(parentIds)) {
            parentsById.put(p.getId(), p);
        }
        return page.map(item -> {
            Part parent = parentsById.get(item.getPartId());
            return new BomItemView(
                    item.getId(),
                    item.getPartId(),
                    item.getSubPartId(),
                    parent != null ? parent.getIpn() : "",
                    parent != null ? parent.getName() : "",
                    parent != null ? parent.getUnit() : "pcs",
                    parent != null && parent.isAssembly(),
                    parent != null && parent.isTrackable(),
                    item.getQuantity(),
                    item.getReference(),
                    item.isOptional(),
                    item.isConsumable(),
                    item.isAllowVariants(),
                    item.isInherited(),
                    item.getNotes(),
                    List.of(),
                    item.getCreatedAt()
            );
        });
    }

    @Transactional
    public BomItemView addBomItem(UUID partId, AddBomItemCommand cmd) {
        Part assembly = partService.requirePart(partId);
        if (!assembly.isAssembly()) {
            throw new BusinessRuleException("PART_NOT_AN_ASSEMBLY: Part '" + assembly.getIpn() + "' must have assembly = true to define a BOM"
            );
        }
        if (cmd.subPartId() == null) {
            throw new ValidationException("subPartId is required");
        }
        Part subPart = partService.requirePart(cmd.subPartId());
        if (cmd.quantity() == null || cmd.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("BOM quantity must be positive");
        }

        requireGoods(subPart);

        // Cycle Detection: Prevent A -> A or A -> B -> ... -> A
        ensureNoBomCycle(partId, subPart.getId());

        if (bomItemRepository.existsByPartIdAndSubPartId(partId, subPart.getId())) {
            throw new ConflictException("Part '" + subPart.getIpn() + "' is already in the BOM of '" + assembly.getIpn() + "'"
            );
        }

        BomItem item = new BomItem();
        item.setPartId(partId);
        item.setSubPartId(subPart.getId());
        item.setQuantity(cmd.quantity());
        item.setReference(cmd.reference());
        item.setOptional(Boolean.TRUE.equals(cmd.optional()));
        item.setConsumable(Boolean.TRUE.equals(cmd.consumable()));
        item.setAllowVariants(cmd.allowVariants == null || cmd.allowVariants);
        item.setInherited(Boolean.TRUE.equals(cmd.inherited));
        item.setNotes(cmd.notes());

        BomItem saved = bomItemRepository.saveAndFlush(item);
        auditRecorder.record(CatalogAuditEntry.createBomItem(toBomSnapshot(saved, assembly.getIpn(), subPart.getIpn())));
        return toView(saved);
    }

    @Transactional
    public void deleteBomItem(UUID bomItemId) {
        BomItem item = bomItemRepository.findById(bomItemId)
                .orElseThrow(() -> new ResourceNotFoundException("BOM item not found"));
        Part assembly = partService.requirePart(item.getPartId());
        Part subPart = partService.requirePart(item.getSubPartId());
        BomItemSnapshot snap = toBomSnapshot(item, assembly.getIpn(), subPart.getIpn());
        bomItemRepository.delete(item);
        auditRecorder.record(CatalogAuditEntry.deleteBomItem(snap));
    }

    @Transactional
    public BomSubstituteView addSubstitute(UUID bomItemId, UUID substitutePartId) {
        BomItem item = bomItemRepository.findById(bomItemId)
                .orElseThrow(() -> new ResourceNotFoundException("BOM item not found"));
        Part sub = partService.requirePart(substitutePartId);
        requireGoods(sub);
        if (substitutePartId.equals(item.getPartId())) {
            throw new BusinessRuleException("Assembly cannot be its own BOM substitute");
        }
        if (substituteRepository.existsByBomItemIdAndPartId(bomItemId, substitutePartId)) {
            throw new ConflictException("Substitute already registered on this BOM item");
        }
        Part assembly = partService.requirePart(item.getPartId());
        Part comp = partService.requirePart(item.getSubPartId());
        BomItemSnapshot before = toBomSnapshot(item, assembly.getIpn(), comp.getIpn());

        BomItemSubstitute s = new BomItemSubstitute();
        s.setBomItemId(bomItemId);
        s.setPartId(substitutePartId);
        BomItemSubstitute saved = substituteRepository.saveAndFlush(s);

        BomItemSnapshot after = toBomSnapshot(item, assembly.getIpn(), comp.getIpn());
        auditRecorder.record(CatalogAuditEntry.editBomItem(before, after));
        return new BomSubstituteView(saved.getId(), bomItemId, sub.getId(), sub.getIpn(), sub.getName());
    }

    private BomItemSnapshot toBomSnapshot(BomItem item, String assemblyIpn, String componentIpn) {
        List<BomSubstituteSnapshot> subs = substituteRepository.findByBomItemIdOrderByCreatedAtAsc(item.getId())
                .stream()
                .map(s -> {
                    String subIpn = partService.findPartsByIds(List.of(s.getPartId())).stream()
                            .findFirst().map(Part::getIpn).orElse("");
                    return new BomSubstituteSnapshot(s.getId(), s.getPartId(), subIpn);
                })
                .toList();
        return new BomItemSnapshot(
                item.getId(), item.getPartId(), assemblyIpn, item.getSubPartId(), componentIpn,
                item.getQuantity(), item.getReference(), item.getNotes(),
                item.isOptional(), item.isAllowVariants(), null, subs
        );
    }

    @Transactional
    public boolean commitImportedBomRow(Map<String, String> mappedRow) {
        String assemblyIpn = mappedRow.getOrDefault("assemblyIpn", "").trim();
        String componentIpn = mappedRow.getOrDefault("componentIpn", "").trim();
        String qtyStr = mappedRow.getOrDefault("quantity", "1").trim();
        if (assemblyIpn.isEmpty() || componentIpn.isEmpty()) {
            return false;
        }
        Part assembly = partService.findFirstPartByIpn(assemblyIpn)
                .orElseThrow(() -> new ResourceNotFoundException("Assembly part not found: " + assemblyIpn));
        Part component = partService.findFirstPartByIpn(componentIpn)
                .orElseThrow(() -> new ResourceNotFoundException("Component part not found: " + componentIpn));

        BigDecimal qty = new BigDecimal(qtyStr);
        addBomItem(assembly.getId(), new AddBomItemCommand(
                component.getId(), qty, mappedRow.getOrDefault("reference", "").trim(),
                false, false, true, false, mappedRow.getOrDefault("notes", "").trim()
        ));
        return true;
    }

    private static void requireGoods(Part component) {
        if (component.isService()) {
            throw new BusinessRuleException("SERVICE_NOT_ALLOWED_IN_BOM: '" + component.getIpn() + "' is a service and cannot be a BOM component");
        }
    }

    private void ensureNoBomCycle(UUID assemblyId, UUID proposedSubPartId) {
        if (assemblyId.equals(proposedSubPartId)) {
            throw new BusinessRuleException("BOM_CYCLE_DETECTED: A part cannot be added to its own Bill of Materials"
            );
        }
        // Walk upward from assemblyId through all parent assemblies; if proposedSubPartId is an ancestor, adding it creates a cycle.
        Set<UUID> visited = new HashSet<>();
        Queue<UUID> queue = new ArrayDeque<>();
        queue.add(assemblyId);
        visited.add(assemblyId);

        while (!queue.isEmpty()) {
            UUID current = queue.poll();
            for (BomItem parentLink : bomItemRepository.findBySubPartIdOrderByCreatedAtAsc(current)) {
                UUID parentId = parentLink.getPartId();
                if (parentId.equals(proposedSubPartId)) {
                    throw new BusinessRuleException("BOM_CYCLE_DETECTED: Adding this component would create a circular BOM dependency"
                    );
                }
                if (visited.add(parentId)) {
                    queue.add(parentId);
                }
            }
        }
    }

    private BomItemView toView(BomItem item) {
        Part sub = partService.requirePart(item.getSubPartId());
        List<BomSubstituteView> subs = new ArrayList<>();
        for (BomItemSubstitute s : substituteRepository.findByBomItemIdOrderByCreatedAtAsc(item.getId())) {
            Part sp = partService.requirePart(s.getPartId());
            subs.add(new BomSubstituteView(s.getId(), item.getId(), sp.getId(), sp.getIpn(), sp.getName()));
        }
        return new BomItemView(
                item.getId(),
                item.getPartId(),
                item.getSubPartId(),
                sub.getIpn(),
                sub.getName(),
                sub.getUnit(),
                sub.isAssembly(),
                sub.isTrackable(),
                item.getQuantity(),
                item.getReference(),
                item.isOptional(),
                item.isConsumable(),
                item.isAllowVariants(),
                item.isInherited(),
                item.getNotes(),
                subs,
                item.getCreatedAt()
        );
    }
}
