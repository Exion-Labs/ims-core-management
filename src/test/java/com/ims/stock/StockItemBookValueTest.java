package com.ims.stock;

import com.ims.stock.domain.model.StockItem;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class StockItemBookValueTest {

    @Test
    void dividingALotKeepsItsValueAndSpreadsTheRounding() {
        StockItem lot = lot("3", "3.333333");
        assertThat(lot.getBookValue()).isEqualTo("10.00");
        List<BigDecimal> values = List.of(lot.deduct(BigDecimal.ONE), lot.deduct(BigDecimal.ONE), lot.deduct(BigDecimal.ONE));
        assertThat(values).allSatisfy(v -> assertThat(v).isBetween(new BigDecimal("3.33"), new BigDecimal("3.34")));
        assertThat(values.stream().reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualTo("10.00");
        assertThat(lot.getBookValue()).isEqualTo("0.00");
    }

    @Test
    void unknownCostStaysUnknown() {
        StockItem lot = lot("5", null);
        assertThat(lot.deduct(BigDecimal.ONE)).isNull();
        lot.increase(BigDecimal.TEN, null);
        assertThat(lot.getBookValue()).isNull();
        StockItem child = new StockItem();
        child.takeFrom(lot, BigDecimal.TWO);
        assertThat(child.getPurchasePrice()).isNull();
        lot.changeUnitCost(new BigDecimal("2"));
        assertThat(lot.getBookValue()).isEqualTo("24.00");
    }

    @Test
    void averageOfLowPricedItemsIsNotRoundedToCents() {
        StockItem lot = lot("10", "0.0012");
        lot.increase(BigDecimal.TEN, new BigDecimal("0.0014"));
        assertThat(lot.getPurchasePrice()).isEqualByComparingTo("0.0013");
    }

    /** After any sequence of splits, merges, removals, and gains, the value left plus the value removed is unchanged. */
    @Test
    void valueIsConservedAcrossRandomOperations() {
        for (int seed = 0; seed < 2000; seed++) {
            Random random = new Random(seed);
            List<StockItem> lots = new ArrayList<>();
            BigDecimal expected = BigDecimal.ZERO;
            for (int i = 0; i < 1 + random.nextInt(4); i++) {
                StockItem lot = lot(String.valueOf(1 + random.nextInt(5000)), BigDecimal.valueOf(random.nextInt(9_000_000), 6).toPlainString());
                lots.add(lot);
                expected = expected.add(lot.getBookValue());
            }
            for (int step = 0; step < 40; step++) {
                StockItem lot = lots.get(random.nextInt(lots.size()));
                if (lot.getQuantity().signum() == 0) {
                    continue;
                }
                BigDecimal units = BigDecimal.valueOf(1 + random.nextInt(lot.getQuantity().intValueExact()));
                switch (random.nextInt(4)) {
                    case 0 -> expected = expected.subtract(lot.deduct(units));
                    case 1 -> {
                        StockItem child = new StockItem();
                        child.takeFrom(lot, units);
                        lots.add(child);
                    }
                    case 2 -> {
                        StockItem target = lots.get(random.nextInt(lots.size()));
                        if (target != lot && target.getQuantity().signum() > 0) {
                            BigDecimal quantity = lot.getQuantity();
                            target.absorb(quantity, lot.deduct(quantity), quantity.multiply(lot.getPurchasePrice()));
                        }
                    }
                    default -> {
                        BigDecimal before = lot.getBookValue();
                        lot.increase(units, null);
                        expected = expected.add(lot.getBookValue()).subtract(before);
                    }
                }
            }
            assertThat(lots.stream().map(StockItem::getBookValue).reduce(BigDecimal.ZERO, BigDecimal::add))
                    .as("seed %d", seed).isEqualByComparingTo(expected);
            assertThat(lots).allSatisfy(l -> assertThat(l.getBookValue()).isNotNegative());
        }
    }

    private static StockItem lot(String quantity, String unitCost) {
        StockItem lot = new StockItem();
        lot.open(new BigDecimal(quantity), unitCost == null ? null : new BigDecimal(unitCost));
        return lot;
    }
}
