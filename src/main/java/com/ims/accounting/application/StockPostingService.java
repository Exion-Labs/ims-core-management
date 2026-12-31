package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.accounting.spi.StockPostingPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Posting rules for stock counts, additions, losses, and cost changes. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class StockPostingService implements StockPostingPort {

    private final JournalPostingService journals;

    public StockPostingService(JournalPostingService journals) {
        this.journals = journals;
    }

    @Override
    public void valueChanged(UUID stockItemId, UUID partId, String item, Cause cause, LocalDate date, BigDecimal change, UUID customerId) {
        if (change.signum() == 0 || !journals.isOpenFor(date)) {
            return;
        }
        LedgerEvent event = switch (cause) {
            case FOUND, OWNER -> LedgerEvent.STOCK_GAINED;
            case LOST -> LedgerEvent.STOCK_LOST;
            case COST_CORRECTED, RETURN_COST_ENTERED -> LedgerEvent.STOCK_COST_CORRECTED;
            case WRITTEN_DOWN -> LedgerEvent.STOCK_WRITTEN_DOWN;
        };
        AccountRole other = switch (cause) {
            case FOUND, LOST, WRITTEN_DOWN -> AccountRole.INVENTORY_LOSSES;
            case OWNER -> AccountRole.OWNER_CAPITAL;
            case COST_CORRECTED -> AccountRole.STOCK_COST_CORRECTIONS;
            case RETURN_COST_ENTERED -> AccountRole.COST_OF_GOODS_SOLD;
        };
        JournalDraft draft = new JournalDraft(date, event, "STOCK_ITEM", stockItemId, journals.nextKey("stock:" + stockItemId), description(cause, item));
        draft.addPart(customerId != null ? AccountRole.COST_OF_GOODS_SOLD : AccountRole.INVENTORY, change, customerId, null, partId);
        draft.addPart(other, change.negate(), null, null, partId);
        journals.post(draft);
    }

    private static String description(Cause cause, String item) {
        return switch (cause) {
            case FOUND -> "Stock added: " + item;
            case OWNER -> "Stock supplied by the owner: " + item;
            case LOST -> "Stock removed: " + item;
            case COST_CORRECTED -> "Cost corrected: " + item;
            case RETURN_COST_ENTERED -> "Cost of returned goods entered: " + item;
            case WRITTEN_DOWN -> "Write-down: " + item;
        };
    }
}
