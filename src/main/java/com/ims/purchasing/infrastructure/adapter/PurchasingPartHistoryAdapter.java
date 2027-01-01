package com.ims.purchasing.infrastructure.adapter;

import com.ims.partner.spi.PartnerReadPort;
import com.ims.purchasing.application.PurchaseOrderService;
import com.ims.purchasing.domain.model.PurchaseOrder;
import com.ims.purchasing.domain.model.PurchaseOrderLineItem;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderRepository;
import com.ims.stock.spi.PartPurchaseHistoryPort;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Component
public class PurchasingPartHistoryAdapter implements PartPurchaseHistoryPort {

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final PurchaseOrderLineItemRepository lineRepository;
    private final PurchaseOrderRepository poRepository;
    private final PartnerReadPort partnerReadPort;

    public PurchasingPartHistoryAdapter(
            PurchaseOrderLineItemRepository lineRepository,
            PurchaseOrderRepository poRepository,
            PartnerReadPort partnerReadPort
    ) {
        this.lineRepository = lineRepository;
        this.poRepository = poRepository;
        this.partnerReadPort = partnerReadPort;
    }

    @Override
    @Transactional(readOnly = true)
    public List<RecentPurchaseRecord> findRecentPurchasesForPart(UUID partId, int limit) {
        int safeLimit = Math.clamp(limit, 1, 20);
        List<PurchaseOrderLineItem> lines = lineRepository.findRecentNonCancelledByPartId(partId, PageRequest.of(0, safeLimit));
        if (lines.isEmpty()) {
            return List.of();
        }

        Set<UUID> poIds = new HashSet<>();
        Set<UUID> spIds = new HashSet<>();
        for (PurchaseOrderLineItem line : lines) {
            poIds.add(line.getPurchaseOrderId());
            if (line.getSupplierPartId() != null) {
                spIds.add(line.getSupplierPartId());
            }
        }

        Map<UUID, PurchaseOrder> posById = new HashMap<>();
        Set<UUID> supplierIds = new HashSet<>();
        for (PurchaseOrder po : poRepository.findAllById(poIds)) {
            posById.put(po.getId(), po);
            if (po.getSupplierId() != null) {
                supplierIds.add(po.getSupplierId());
            }
        }

        Map<UUID, PartnerReadPort.CompanySummary> suppliersById = partnerReadPort.getCompanySummaries(supplierIds);
        Map<UUID, PartnerReadPort.SupplierPartSummary> spById = partnerReadPort.getSupplierPartSummaries(spIds);

        List<RecentPurchaseRecord> result = new ArrayList<>(lines.size());
        for (PurchaseOrderLineItem line : lines) {
            PurchaseOrder po = posById.get(line.getPurchaseOrderId());
            if (po == null) continue;

            PartnerReadPort.CompanySummary supplier = suppliersById.get(po.getSupplierId());
            PartnerReadPort.SupplierPartSummary sp = spById.get(line.getSupplierPartId());

            LocalDate orderDate = orderDate(po);

            BigDecimal packQty = line.getPackQuantity() != null && line.getPackQuantity().compareTo(BigDecimal.ZERO) > 0
                    ? line.getPackQuantity()
                    : BigDecimal.ONE;
            BigDecimal unitPrice = line.getUnitPrice() != null ? line.getUnitPrice() : BigDecimal.ZERO;
            BigDecimal discPct = line.getDiscountPercent() != null ? line.getDiscountPercent() : BigDecimal.ZERO;

            BigDecimal discountFactor = BigDecimal.ONE.subtract(discPct.divide(HUNDRED, 8, RoundingMode.HALF_UP))
                    .max(BigDecimal.ZERO);
            BigDecimal netPackPrice = unitPrice.multiply(discountFactor).setScale(6, RoundingMode.HALF_UP);
            BigDecimal internalUnitCost = netPackPrice.divide(packQty, 6, RoundingMode.HALF_UP);

            result.add(new RecentPurchaseRecord(
                    po.getId(),
                    po.getReference(),
                    po.getStatus(),
                    orderDate,
                    po.getSupplierId(),
                    po.isWalkIn() ? po.getGuestName() : supplier != null ? supplier.name() : "",
                    sp != null ? sp.sku() : "",
                    line.getQuantity(),
                    packQty,
                    unitPrice,
                    discPct,
                    netPackPrice,
                    internalUnitCost,
                    line.getCurrency() != null ? line.getCurrency() : po.getCurrency()
            ));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ReceivedPurchase> findLastReceivedPurchase(UUID partId) {
        return lineRepository.findLastReceivedByPartId(partId, PageRequest.of(0, 1)).stream().findFirst()
                .flatMap(line -> poRepository.findById(line.getPurchaseOrderId()).map(po -> new ReceivedPurchase(
                        po.getId(),
                        po.getReference(),
                        po.getLastDeliveryDate() != null ? po.getLastDeliveryDate() : orderDate(po),
                        PurchaseOrderService.stockUnitCost(po, lineRepository.findByPurchaseOrderIdOrderByCreatedAtAsc(po.getId()), line)
                )));
    }

    private static LocalDate orderDate(PurchaseOrder po) {
        return po.getIssueDate() != null ? po.getIssueDate() : po.getCreatedAt().atZone(ZoneOffset.UTC).toLocalDate();
    }
}
