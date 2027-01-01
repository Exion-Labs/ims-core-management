package com.ims.catalog.application;

import com.ims.catalog.domain.model.BomItem;
import com.ims.catalog.domain.model.Part;
import com.ims.catalog.domain.model.PartCategory;
import com.ims.catalog.infrastructure.persistence.BomItemRepository;
import com.ims.catalog.infrastructure.persistence.PartCategoryRepository;
import com.ims.catalog.infrastructure.persistence.PartRepository;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.shared.exception.ResourceNotFoundException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class CatalogQueryService implements CatalogReadPort {

    private final PartRepository partRepository;
    private final PartCategoryRepository categoryRepository;
    private final BomItemRepository bomItemRepository;

    public CatalogQueryService(
            PartRepository partRepository,
            PartCategoryRepository categoryRepository,
            BomItemRepository bomItemRepository
    ) {
        this.partRepository = partRepository;
        this.categoryRepository = categoryRepository;
        this.bomItemRepository = bomItemRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PartThreshold> findPartThreshold(UUID partId) {
        return partRepository.findById(partId).map(p -> new PartThreshold(
                p.getId(),
                p.getIpn(),
                p.getName(),
                p.getUnit(),
                p.getMinimumStock(),
                p.isActive()
        ));
    }

    @Override
    @Transactional(readOnly = true)
    public PartSummary requirePartSummary(UUID partId) {
        Part part = partRepository.findById(partId)
                .orElseThrow(() -> new ResourceNotFoundException("Part not found: " + partId));
        return toSummary(part);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PartSummary> findPartSummary(UUID partId) {
        return partRepository.findById(partId).map(this::toSummary);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PartQuickCatalogInfo> findPartQuickCatalogInfo(UUID partId) {
        return partRepository.findById(partId).map(p -> {
            String categoryPath = null;
            if (p.getCategoryId() != null) {
                categoryPath = categoryRepository.findById(p.getCategoryId())
                        .map(PartCategory::getPathString)
                        .orElse(null);
            }
            Map<String, Object> meta = p.getMetadata();
            return new PartQuickCatalogInfo(
                    p.getId(),
                    p.getIpn(),
                    p.getName(),
                    p.getDescription(),
                    categoryPath,
                    p.getRevision(),
                    p.getUnit(),
                    p.getMinimumStock(),
                    p.isActive(),
                    p.isTrackable(),
                    p.isPurchaseable(),
                    p.isSalable(),
                    readMetaDecimal(meta, "costPrice"),
                    readMetaDecimal(meta, "sellingPrice")
            );
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, ServiceBookingInfo> getServiceBookingInfos(Collection<UUID> partIds) {
        Map<UUID, ServiceBookingInfo> result = new HashMap<>();
        for (Part p : partRepository.findAllById(partIds)) {
            BigDecimal price = readMetaDecimal(p.getMetadata(), "sellingPrice");
            result.put(p.getId(), new ServiceBookingInfo(
                    p.getId(), p.getName(), p.isService(), p.isActive(), p.isSalable(),
                    p.getServiceDurationMins(), p.getServiceBufferMins(),
                    price != null && price.signum() >= 0 ? price : null,
                    readCurrency(p.getMetadata())
            ));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, PartPrices> getPartPrices(Collection<UUID> partIds) {
        Map<UUID, PartPrices> result = new HashMap<>();
        for (Part p : partRepository.findAllById(partIds)) {
            Map<String, Object> meta = p.getMetadata();
            result.put(p.getId(), new PartPrices(
                    readMetaDecimal(meta, "costPrice"), readMetaDecimal(meta, "sellingPrice"), readCurrency(meta)));
        }
        return result;
    }

    static String readCurrency(Map<String, Object> meta) {
        return meta != null && meta.get("currency") instanceof String c && !c.isBlank() ? c.trim() : null;
    }

    private static BigDecimal readMetaDecimal(Map<String, Object> meta, String key) {
        if (meta == null) return null;
        Object raw = meta.get(key);
        if (raw instanceof BigDecimal bd) return bd;
        if (raw instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return new BigDecimal(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, PartSummary> getPartSummaries(Collection<UUID> partIds) {
        Map<UUID, PartSummary> result = new HashMap<>();
        if (partIds == null || partIds.isEmpty()) {
            return result;
        }
        for (Part p : partRepository.findAllById(partIds)) {
            result.put(p.getId(), toSummary(p));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> listVariantIds(UUID templatePartId) {
        return partRepository.findByVariantOfIdOrderByIpnAsc(templatePartId).stream()
                .map(Part::getId)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> listAllPartIds() {
        return partRepository.findAll().stream().map(Part::getId).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PartSummary> listPartSummariesPage(int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.clamp(size, 1, 500);
        return partRepository.findAll(PageRequest.of(safePage, safeSize)).getContent().stream()
                .map(this::toSummary)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long countParts() {
        return partRepository.count();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PartSummary> searchPartsByKeyword(String query, int limit) {
        int safeLimit = Math.clamp(limit, 1, 100);
        return partRepository.searchByKeyword(query, PageRequest.of(0, safeLimit)).stream()
                .map(this::toSummary)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PartSummary> findPartByIpn(String ipn, String revision) {
        if (ipn == null || ipn.isBlank()) {
            return Optional.empty();
        }
        String trimmed = ipn.trim();
        String normIpn = trimmed.toUpperCase(Locale.ROOT);
        String normRev = PartService.normalizeRevision(revision);
        Optional<Part> direct = partRepository.findFirstByIpnIgnoreCaseAndRevisionIgnoreCase(normIpn, normRev);
        if (direct.isPresent()) {
            return direct.map(this::toSummary);
        }
        List<Part> legacy = partRepository.findByLegacyIpnAndRevisionIgnoreCase(trimmed, normRev, PageRequest.of(0, 2));
        return legacy.size() == 1 ? Optional.of(toSummary(legacy.getFirst())) : Optional.empty();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PartSummary> findFirstPartByIpn(String ipn) {
        if (ipn == null || ipn.isBlank()) {
            return Optional.empty();
        }
        String trimmed = ipn.trim();
        Optional<Part> direct = partRepository.findFirstByIpnIgnoreCaseOrderByRevisionAsc(trimmed.toUpperCase(Locale.ROOT));
        if (direct.isPresent()) {
            return direct.map(this::toSummary);
        }
        List<Part> legacy = partRepository.findByLegacyIpnIgnoreCase(trimmed, PageRequest.of(0, 2));
        return legacy.size() == 1 ? Optional.of(toSummary(legacy.getFirst())) : Optional.empty();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> searchMatchingPartIds(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.clamp(limit, 1, 500);
        return partRepository.findMatchingPartIds(query.trim(), PageRequest.of(0, safeLimit));
    }

    @Override
    @Transactional(readOnly = true)
    public List<BomItemSummary> listBomItems(UUID assemblyPartId) {
        requirePartSummary(assemblyPartId);
        List<BomItem> items = bomItemRepository.findByPartIdOrderByCreatedAtAsc(assemblyPartId);
        if (items.isEmpty()) {
            return List.of();
        }
        List<UUID> subIds = items.stream().map(BomItem::getSubPartId).distinct().toList();
        Map<UUID, PartSummary> partsById = getPartSummaries(subIds);
        return items.stream().map(item -> {
            PartSummary sub = partsById.get(item.getSubPartId());
            return new BomItemSummary(
                    item.getId(),
                    item.getSubPartId(),
                    sub != null ? sub.ipn() : "",
                    sub != null ? sub.name() : "",
                    sub != null ? sub.unit() : "pcs",
                    sub != null && sub.assembly(),
                    item.getQuantity(),
                    item.isOptional(),
                    item.isConsumable(),
                    item.getReference()
            );
        }).toList();
    }

    private PartSummary toSummary(Part p) {
        return new PartSummary(
                p.getId(),
                p.getIpn(),
                p.getName(),
                p.getDescription(),
                p.getUnit(),
                p.getRevision(),
                p.isActive(),
                p.isAssembly(),
                p.isComponent(),
                p.isTrackable(),
                p.isPurchaseable(),
                p.isSalable(),
                p.isVirtual()
        );
    }
}
