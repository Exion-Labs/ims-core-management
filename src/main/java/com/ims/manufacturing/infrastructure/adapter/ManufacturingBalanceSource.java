package com.ims.manufacturing.infrastructure.adapter;

import com.ims.accounting.spi.BalanceSource;
import com.ims.manufacturing.domain.model.BuildOrder;
import com.ims.manufacturing.infrastructure.persistence.BuildOrderRepository;
import org.springframework.stereotype.Component;

import java.util.List;

/** Build costs are not recorded in the ledger yet, so no build can be open when the books start. */
@Component
public class ManufacturingBalanceSource implements BalanceSource {

    private final BuildOrderRepository buildRepository;

    public ManufacturingBalanceSource(BuildOrderRepository buildRepository) {
        this.buildRepository = buildRepository;
    }

    @Override
    public List<Balance> balances() {
        return List.of();
    }

    @Override
    public List<Blocker> blockers() {
        List<String> open = buildRepository.findByStatusNotIn(
                        List.of(BuildOrder.Status.COMPLETED.name(), BuildOrder.Status.CANCELLED.name())).stream()
                .map(BuildOrder::getReference).toList();
        return open.isEmpty() ? List.of() : List.of(new Blocker("OPEN_BUILDS", "Complete or cancel these builds first.", open));
    }
}
