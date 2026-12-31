package com.ims.stock.application.adapter;

import com.ims.accounting.spi.BalanceSource;
import com.ims.stock.application.StockValuationService;
import org.springframework.stereotype.Component;

import java.util.List;

/** The value of the stock that the business owns. */
@Component
public class StockBalanceSource implements BalanceSource {

    private final StockValuationService valuation;

    public StockBalanceSource(StockValuationService valuation) {
        this.valuation = valuation;
    }

    @Override
    public List<Balance> balances() {
        var value = valuation.currentValue().totalValue();
        return value.signum() == 0 ? List.of() : List.of(new Balance(Kind.STOCK, value, null, null, "Stock on hand", null));
    }

    @Override
    public List<Blocker> blockers() {
        long unknown = valuation.currentValue().lotsWithoutCost();
        return unknown == 0 ? List.of() : List.of(new Blocker("STOCK_WITHOUT_COST",
                "Enter the cost of the stock lots that have none. Lots without a cost: " + unknown + ".", List.of()));
    }
}
