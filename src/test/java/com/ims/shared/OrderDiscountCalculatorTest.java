package com.ims.shared;

import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderDiscountCalculatorTest {

    @Test
    void normalizesDiscountsAndValidatesBounds() {
        assertThat(OrderDiscountCalculator.normalizeDiscountPercent(null)).isEqualByComparingTo("0.0000");
        assertThatThrownBy(() -> OrderDiscountCalculator.normalizeDiscountPercent(new BigDecimal("101")))
                .isInstanceOf(ValidationException.class);

        assertThatThrownBy(() -> OrderDiscountCalculator.normalizeHeaderDiscount("BAD", BigDecimal.ONE))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> OrderDiscountCalculator.normalizeHeaderDiscount("PERCENT", new BigDecimal("120")))
                .isInstanceOf(ValidationException.class);

        assertThatThrownBy(() -> OrderDiscountCalculator.validateFixedDiscountWithinSubtotal(
                OrderDiscountCalculator.DiscountType.FIXED, new BigDecimal("100"), new BigDecimal("80"), true
        )).isInstanceOf(ValidationException.class);
    }

    @Test
    void computesLineAndOrderDiscountsProRatedAcrossLines() {
        var lines = List.of(
                new OrderDiscountCalculator.LineInput<>("L1", new BigDecimal("2"), new BigDecimal("50"), new BigDecimal("10")),
                new OrderDiscountCalculator.LineInput<>("L2", new BigDecimal("1"), new BigDecimal("10"), BigDecimal.ZERO)
        );
        var breakdown = OrderDiscountCalculator.compute(lines, "FIXED", new BigDecimal("10"));
        assertThat(breakdown.grossSubtotal()).isEqualByComparingTo("110.0000");
        assertThat(breakdown.subtotal()).isEqualByComparingTo("100.0000");
        assertThat(breakdown.netMerchandiseTotal()).isEqualByComparingTo("90.0000");
        BigDecimal sum = breakdown.linesByKey().get("L1").effectiveLineTotal()
                .add(breakdown.linesByKey().get("L2").effectiveLineTotal());
        assertThat(sum).isEqualByComparingTo("90.0000");
    }

    @Test
    void savedDiscountShareKeepsItsAmountWhenOtherLinesOrUnitsAreAdded() {
        var original = OrderDiscountCalculator.compute(List.of(
                new OrderDiscountCalculator.LineInput<>("L1", new BigDecimal("3"), new BigDecimal("33.33"), BigDecimal.ZERO),
                new OrderDiscountCalculator.LineInput<>("L2", new BigDecimal("7"), new BigDecimal("12.5"), BigDecimal.ZERO)
        ), "FIXED", new BigDecimal("10"));
        var share1 = OrderDiscountCalculator.discountShare(original.linesByKey().get("L1"), new BigDecimal("3"));
        var share2 = OrderDiscountCalculator.discountShare(original.linesByKey().get("L2"), new BigDecimal("7"));

        // L1 grows by one unit, L2 is reduced to 2 units, and L3 is new.
        var changed = OrderDiscountCalculator.compute(List.of(
                new OrderDiscountCalculator.LineInput<>("L1", new BigDecimal("4"), new BigDecimal("33.33"), BigDecimal.ZERO,
                        share1.perUnit(), share1.units()),
                new OrderDiscountCalculator.LineInput<>("L2", new BigDecimal("2"), new BigDecimal("12.5"), BigDecimal.ZERO,
                        share2.perUnit(), share2.units()),
                new OrderDiscountCalculator.LineInput<>("L3", BigDecimal.ONE, new BigDecimal("500"), BigDecimal.ZERO)
        ), "FIXED", new BigDecimal("10"));

        BigDecimal l1 = original.linesByKey().get("L1").allocatedOrderDiscount();
        assertThat(changed.linesByKey().get("L1").allocatedOrderDiscount()).isEqualByComparingTo(l1);
        // The unit price is unchanged; the line total is rounded to whole cents.
        assertThat(changed.linesByKey().get("L2").effectiveLineTotal())
                .isEqualByComparingTo(Money.amount(new BigDecimal("2"), original.linesByKey().get("L2").effectiveUnitPrice()));
        assertThat(changed.linesByKey().get("L3").allocatedOrderDiscount()).isEqualByComparingTo("0");
        assertThat(changed.subtotal().subtract(changed.orderDiscountAmount())).isEqualByComparingTo(changed.netMerchandiseTotal());
        assertThat(changed.lines().stream().map(OrderDiscountCalculator.LineBreakdown::effectiveLineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(changed.netMerchandiseTotal());
    }
}
