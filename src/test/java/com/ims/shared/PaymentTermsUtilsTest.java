package com.ims.shared;

import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentTermsUtilsTest {

    @Test
    void resolveTermsAndDueDateAndPaymentStatusAndAging() {
        LocalDate anchor = LocalDate.of(2026, 5, 1);

        assertThat(PaymentTermsUtils.normalizeCompanyDefaultTerms(null)).isNull();
        assertThatThrownBy(() -> PaymentTermsUtils.normalizeCompanyDefaultTerms("CUSTOM"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> PaymentTermsUtils.normalizeCompanyDefaultTerms("BOGUS"))
                .isInstanceOf(ValidationException.class);

        var net30 = PaymentTermsUtils.resolveTermsAndDueDate(null, null, "NET_30", anchor);
        assertThat(net30.terms()).isEqualTo(PaymentTermsUtils.PaymentTerms.NET_30);
        assertThat(net30.dueDate()).isEqualTo(anchor.plusDays(30));

        assertThatThrownBy(() -> PaymentTermsUtils.resolveTermsAndDueDate("CUSTOM", null, null, anchor))
                .isInstanceOf(ValidationException.class);

        assertThat(PaymentTermsUtils.computePaymentStatus("CANCELLED", true, BigDecimal.TEN, BigDecimal.TEN))
                .isEqualTo("UNPAID");
        assertThat(PaymentTermsUtils.computePaymentStatus("OPEN", true, BigDecimal.ZERO, BigDecimal.ZERO))
                .isEqualTo("PAID");
        assertThat(PaymentTermsUtils.computePaymentStatus("OPEN", true, new BigDecimal("100"), new BigDecimal("40")))
                .isEqualTo("PARTIALLY_PAID");
        assertThat(PaymentTermsUtils.computePaymentStatus("OPEN", true, new BigDecimal("100"), new BigDecimal("100")))
                .isEqualTo("PAID");

        assertThat(PaymentTermsUtils.daysOverdue("OPEN", new BigDecimal("50"), anchor, anchor.plusDays(45)))
                .isEqualTo(45L);
        assertThat(PaymentTermsUtils.classifyAgingBucket(0)).isEqualTo(PaymentTermsUtils.AgingBucket.CURRENT);
        assertThat(PaymentTermsUtils.classifyAgingBucket(15)).isEqualTo(PaymentTermsUtils.AgingBucket.DAYS_1_30);
        assertThat(PaymentTermsUtils.classifyAgingBucket(45)).isEqualTo(PaymentTermsUtils.AgingBucket.DAYS_31_60);
        assertThat(PaymentTermsUtils.classifyAgingBucket(90)).isEqualTo(PaymentTermsUtils.AgingBucket.DAYS_61_PLUS);

        assertThat(PaymentTermsUtils.normalizePaymentMethod("card", "CASH", Set.of("CASH", "CARD")))
                .isEqualTo("CARD");
        assertThatThrownBy(() -> PaymentTermsUtils.normalizePaymentMethod("CRYPTO", "CASH", Set.of("CASH")))
                .isInstanceOf(ValidationException.class);
    }
}
