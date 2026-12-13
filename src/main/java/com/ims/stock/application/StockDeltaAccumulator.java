package com.ims.stock.application;

import com.ims.stock.domain.model.*;
import com.ims.stock.infrastructure.persistence.*;
import com.ims.shared.exception.*;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.events.PartCreatedEvent;
import com.ims.common.events.PartThresholdUpdatedEvent;
import com.ims.common.outbox.OutboxWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Transaction-scoped accumulator that collects PartStockSummary counter deltas per Part
 * and flushes them once per part in deterministic UUID order via an HQL bulk update inside
 * TransactionSynchronization.beforeCommit Ã¢â‚¬â€ preventing lock contention and deadlocks under high concurrency.
 */
@Component
public class StockDeltaAccumulator {

    private static final Logger log = LoggerFactory.getLogger(StockDeltaAccumulator.class);
    private static final String TX_RESOURCE_KEY = StockDeltaAccumulator.class.getName() + ".DELTAS";

    public static final class PartDelta {
        private BigDecimal inStock = BigDecimal.ZERO;
        private BigDecimal allocatedToBuilds = BigDecimal.ZERO;
        private BigDecimal allocatedToSales = BigDecimal.ZERO;
        private BigDecimal onOrder = BigDecimal.ZERO;
        private BigDecimal inProduction = BigDecimal.ZERO;

        public void addInStock(BigDecimal delta) {
            if (delta != null) {
                this.inStock = this.inStock.add(delta);
            }
        }

        public void addAllocatedToBuilds(BigDecimal delta) {
            if (delta != null) {
                this.allocatedToBuilds = this.allocatedToBuilds.add(delta);
            }
        }

        public void addAllocatedToSales(BigDecimal delta) {
            if (delta != null) {
                this.allocatedToSales = this.allocatedToSales.add(delta);
            }
        }

        public void addOnOrder(BigDecimal delta) {
            if (delta != null) {
                this.onOrder = this.onOrder.add(delta);
            }
        }

        public void addInProduction(BigDecimal delta) {
            if (delta != null) {
                this.inProduction = this.inProduction.add(delta);
            }
        }

        public boolean isNonZero() {
            return inStock.compareTo(BigDecimal.ZERO) != 0
                    || allocatedToBuilds.compareTo(BigDecimal.ZERO) != 0
                    || allocatedToSales.compareTo(BigDecimal.ZERO) != 0
                    || onOrder.compareTo(BigDecimal.ZERO) != 0
                    || inProduction.compareTo(BigDecimal.ZERO) != 0;
        }
    }

    private final PartStockSummaryRepository summaryRepository;
    private final ObjectProvider<CatalogReadPort> catalogReadPortProvider;
    private final ObjectProvider<OutboxWriter> outboxWriterProvider;

    public StockDeltaAccumulator(PartStockSummaryRepository summaryRepository) {
        this.summaryRepository = summaryRepository;
        this.catalogReadPortProvider = null;
        this.outboxWriterProvider = null;
    }

    @Autowired
    public StockDeltaAccumulator(
            PartStockSummaryRepository summaryRepository,
            ObjectProvider<CatalogReadPort> catalogReadPortProvider,
            ObjectProvider<OutboxWriter> outboxWriterProvider
    ) {
        this.summaryRepository = summaryRepository;
        this.catalogReadPortProvider = catalogReadPortProvider;
        this.outboxWriterProvider = outboxWriterProvider;
    }

    @EventListener
    public void onPartCreated(PartCreatedEvent event) {
        ensureSummaryRowExists(event.partId());
    }

    @EventListener
    public void onPartThresholdUpdated(PartThresholdUpdatedEvent event) {
        OutboxWriter outbox = outboxWriterProvider != null ? outboxWriterProvider.getIfAvailable() : null;
        if (outbox == null || !event.active() || event.minimumStock() == null
                || event.minimumStock().compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        BigDecimal available = summaryRepository.findByPartId(event.partId())
                .map(PartStockSummary::getAvailableStock)
                .orElse(BigDecimal.ZERO);
        if (available.compareTo(event.minimumStock()) >= 0) {
            return;
        }
        String eventType = available.compareTo(BigDecimal.ZERO) <= 0
                ? "stock.out_of_stock"
                : "stock.low_threshold";
        log.info("Part threshold updated for {} ({}): available {} < min {}, enqueuing {}",
                event.partId(), event.ipn(), available, event.minimumStock(), eventType);
        outbox.enqueue(eventType, "PART", event.partId(), Map.of(
                "partId", event.partId().toString(),
                "ipn", event.ipn() != null ? event.ipn() : "",
                "partName", event.name() != null ? event.name() : "",
                "unit", event.unit() != null ? event.unit() : "",
                "availableStock", available.max(BigDecimal.ZERO).stripTrailingZeros().toPlainString(),
                "minimumStock", event.minimumStock().stripTrailingZeros().toPlainString()
        ));
    }

    public PartStockSummary ensureSummaryRowExists(UUID partId) {
        return summaryRepository.findByPartId(partId).orElseGet(() -> {
            PartStockSummary s = new PartStockSummary();
            s.setPartId(partId);
            return summaryRepository.saveAndFlush(s);
        });
    }

    public void addInStockDelta(UUID partId, BigDecimal delta) {
        if (delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        getOrRegisterPartDelta(partId).addInStock(delta);
    }

    public void addAllocatedToBuildsDelta(UUID partId, BigDecimal delta) {
        if (delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        getOrRegisterPartDelta(partId).addAllocatedToBuilds(delta);
    }

    public void addAllocatedToSalesDelta(UUID partId, BigDecimal delta) {
        if (delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        getOrRegisterPartDelta(partId).addAllocatedToSales(delta);
    }

    public void addOnOrderDelta(UUID partId, BigDecimal delta) {
        if (delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        getOrRegisterPartDelta(partId).addOnOrder(delta);
    }

    public void addInProductionDelta(UUID partId, BigDecimal delta) {
        if (delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }
        getOrRegisterPartDelta(partId).addInProduction(delta);
    }

    /**
     * Immediately flushes any accumulated deltas in the current transaction (sorted by partId)
     * so subsequent reads within the same transaction see the updated counters.
     */
    @SuppressWarnings("unchecked")
    public void flushCurrentTransactionDeltas() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TreeMap<UUID, PartDelta> map = (TreeMap<UUID, PartDelta>) TransactionSynchronizationManager.getResource(TX_RESOURCE_KEY);
        if (map == null || map.isEmpty()) {
            return;
        }
        TreeMap<UUID, PartDelta> snapshot = new TreeMap<>(map);
        map.clear();

        for (Map.Entry<UUID, PartDelta> entry : snapshot.entrySet()) {
            UUID partId = entry.getKey();
            PartDelta d = entry.getValue();
            if (!d.isNonZero()) {
                continue;
            }
            BigDecimal availableDelta = d.inStock.subtract(d.allocatedToBuilds).subtract(d.allocatedToSales);
            BigDecimal prevAvailable = null;
            if (availableDelta.compareTo(BigDecimal.ZERO) < 0) {
                prevAvailable = summaryRepository.findByPartId(partId)
                        .map(PartStockSummary::getAvailableStock)
                        .orElse(BigDecimal.ZERO);
            }
            int updated = summaryRepository.applyDeltas(
                    partId,
                    d.inStock,
                    d.allocatedToBuilds,
                    d.allocatedToSales,
                    d.onOrder,
                    d.inProduction
            );
            if (updated == 0) {
                PartStockSummary created = new PartStockSummary();
                created.setPartId(partId);
                created.setInStock(d.inStock);
                created.setAllocatedToBuilds(d.allocatedToBuilds);
                created.setAllocatedToSales(d.allocatedToSales);
                created.setOnOrder(d.onOrder);
                created.setInProduction(d.inProduction);
                summaryRepository.saveAndFlush(created);
            }
            if (prevAvailable != null) {
                checkLowStockThreshold(partId, prevAvailable, prevAvailable.add(availableDelta));
            }
        }
    }

    private void checkLowStockThreshold(UUID partId, BigDecimal prevAvailable, BigDecimal newAvailable) {
        CatalogReadPort catalog = catalogReadPortProvider != null ? catalogReadPortProvider.getIfAvailable() : null;
        OutboxWriter outbox = outboxWriterProvider != null ? outboxWriterProvider.getIfAvailable() : null;
        if (catalog == null || outbox == null) {
            return;
        }
        catalog.findPartThreshold(partId).ifPresent(part -> {
            BigDecimal min = part.minimumStock();
            if (!part.active() || min == null || min.compareTo(BigDecimal.ZERO) <= 0) {
                return;
            }
            String eventType = null;
            if (prevAvailable.compareTo(BigDecimal.ZERO) > 0 && newAvailable.compareTo(BigDecimal.ZERO) <= 0) {
                eventType = "stock.out_of_stock";
            } else if (prevAvailable.compareTo(min) >= 0
                    && newAvailable.compareTo(min) < 0
                    && newAvailable.compareTo(BigDecimal.ZERO) > 0) {
                eventType = "stock.low_threshold";
            }
            if (eventType != null) {
                log.info("Stock threshold crossed for part {} ({}): {} -> {} (min {}), enqueuing {}",
                        partId, part.ipn(), prevAvailable, newAvailable, min, eventType);
                outbox.enqueue(eventType, "PART", partId, Map.of(
                        "partId", partId.toString(),
                        "ipn", part.ipn() != null ? part.ipn() : "",
                        "partName", part.name() != null ? part.name() : "",
                        "unit", part.unit() != null ? part.unit() : "",
                        "availableStock", newAvailable.max(BigDecimal.ZERO).stripTrailingZeros().toPlainString(),
                        "minimumStock", min.stripTrailingZeros().toPlainString()
                ));
            }
        });
    }

    @SuppressWarnings("unchecked")
    private PartDelta getOrRegisterPartDelta(UUID partId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("StockDeltaAccumulator requires an active transaction");
        }
        TreeMap<UUID, PartDelta> map = (TreeMap<UUID, PartDelta>) TransactionSynchronizationManager.getResource(TX_RESOURCE_KEY);
        if (map == null) {
            map = new TreeMap<>();
            TransactionSynchronizationManager.bindResource(TX_RESOURCE_KEY, map);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    if (!readOnly) {
                        flushCurrentTransactionDeltas();
                    }
                }

                @Override
                public void afterCompletion(int status) {
                    if (TransactionSynchronizationManager.hasResource(TX_RESOURCE_KEY)) {
                        TransactionSynchronizationManager.unbindResource(TX_RESOURCE_KEY);
                    }
                }
            });
        }
        return map.computeIfAbsent(partId, k -> new PartDelta());
    }
}
