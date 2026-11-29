package com.ims.shared;

import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderDiscountCalculatorTest {

    @Test
    void computesLinePercentAndOrderPercentDiscounts() {
        var breakdown = OrderDiscountCalculator.compute(
                List.of(
                        new OrderDiscountCalculator.LineInput<>("L1", new BigDecimal("2"), new BigDecimal("100.00"), new BigDecimal("10")),
                        new OrderDiscountCalculator.LineInput<>("L2", new BigDecimal("1"), new BigDecimal("20.00"), BigDecimal.ZERO)
                ),
                "PERCENT",
                new BigDecimal("5")
        );

        assertThat(breakdown.grossSubtotal()).isEqualByComparingTo("220.0000");
        assertThat(breakdown.lineDiscountTotal()).isEqualByComparingTo("20.0000");
        assertThat(breakdown.subtotal()).isEqualByComparingTo("200.0000");
        assertThat(breakdown.orderDiscountAmount()).isEqualByComparingTo("10.0000");
        assertThat(breakdown.netMerchandiseTotal()).isEqualByComparingTo("190.0000");
        assertThat(breakdown.totalDiscountAmount()).isEqualByComparingTo("30.0000");

        var l1 = breakdown.linesByKey().get("L1");
        assertThat(l1.netUnitPrice()).isEqualByComparingTo("90.000000");
        assertThat(l1.lineTotal()).isEqualByComparingTo("180.0000");
        assertThat(l1.allocatedOrderDiscount()).isEqualByComparingTo("9.0000");
        assertThat(l1.effectiveLineTotal()).isEqualByComparingTo("171.0000");
        assertThat(l1.effectiveUnitPrice()).isEqualByComparingTo("85.500000");
    }

    @Test
    void distributesFixedDiscountWithZeroPennyDrift() {
        var breakdown = OrderDiscountCalculator.compute(
                List.of(
                        new OrderDiscountCalculator.LineInput<>("L1", BigDecimal.ONE, new BigDecimal("33.33"), BigDecimal.ZERO),
                        new OrderDiscountCalculator.LineInput<>("L2", BigDecimal.ONE, new BigDecimal("33.33"), BigDecimal.ZERO),
                        new OrderDiscountCalculator.LineInput<>("L3", BigDecimal.ONE, new BigDecimal("33.34"), BigDecimal.ZERO)
                ),
                "FIXED",
                new BigDecimal("10.00")
        );

        assertThat(breakdown.subtotal()).isEqualByComparingTo("100.0000");
        assertThat(breakdown.orderDiscountAmount()).isEqualByComparingTo("10.0000");
        assertThat(breakdown.netMerchandiseTotal()).isEqualByComparingTo("90.0000");

        BigDecimal sumEffective = breakdown.lines().stream()
                .map(OrderDiscountCalculator.LineBreakdown::effectiveLineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(sumEffective).isEqualByComparingTo(breakdown.netMerchandiseTotal());
    }

    @Test
    void handlesNullSalePriceGracefully() {
        var breakdown = OrderDiscountCalculator.compute(
                List.of(
                        new OrderDiscountCalculator.LineInput<>("L1", new BigDecimal("5"), null, new BigDecimal("10")),
                        new OrderDiscountCalculator.LineInput<>("L2", new BigDecimal("2"), new BigDecimal("50.00"), new BigDecimal("10"))
                ),
                "PERCENT",
                new BigDecimal("10")
        );

        assertThat(breakdown.subtotal()).isEqualByComparingTo("90.0000");
        assertThat(breakdown.netMerchandiseTotal()).isEqualByComparingTo("81.0000");
        var l1 = breakdown.linesByKey().get("L1");
        assertThat(l1.netUnitPrice()).isNull();
        assertThat(l1.effectiveUnitPrice()).isNull();
        assertThat(l1.effectiveLineTotal()).isEqualByComparingTo("0.0000");
    }

    @Test
    void rejectsInvalidDiscountValues() {
        assertThatThrownBy(() -> OrderDiscountCalculator.normalizeDiscountPercent(new BigDecimal("101")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> OrderDiscountCalculator.normalizeHeaderDiscount("PERCENT", new BigDecimal("120")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> OrderDiscountCalculator.normalizeHeaderDiscount("NONE", new BigDecimal("5")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> OrderDiscountCalculator.validateFixedDiscountWithinSubtotal(
                OrderDiscountCalculator.DiscountType.FIXED,
                new BigDecimal("150"),
                new BigDecimal("100"),
                true
        )).isInstanceOf(ValidationException.class);
    }
}
