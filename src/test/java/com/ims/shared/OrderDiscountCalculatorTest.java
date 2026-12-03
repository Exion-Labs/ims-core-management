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
}
