package com.ims.shared;

import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentTermsUtilsTest {

    @Test
    void resolvesStandardTermsAndPartnerDefaults() {
        LocalDate anchor = LocalDate.of(2026, 11, 1);

        var r1 = PaymentTermsUtils.resolveTermsAndDueDate(null, null, null, anchor);
        assertThat(r1.terms()).isEqualTo(PaymentTermsUtils.PaymentTerms.DUE_ON_RECEIPT);
        assertThat(r1.dueDate()).isEqualTo(LocalDate.of(2026, 11, 1));

        var r2 = PaymentTermsUtils.resolveTermsAndDueDate(null, null, "NET_30", anchor);
        assertThat(r2.terms()).isEqualTo(PaymentTermsUtils.PaymentTerms.NET_30);
        assertThat(r2.dueDate()).isEqualTo(LocalDate.of(2026, 12, 1));

        var r3 = PaymentTermsUtils.resolveTermsAndDueDate("NET_15", null, "NET_60", anchor);
        assertThat(r3.terms()).isEqualTo(PaymentTermsUtils.PaymentTerms.NET_15);
        assertThat(r3.dueDate()).isEqualTo(LocalDate.of(2026, 11, 16));

        var r4 = PaymentTermsUtils.resolveTermsAndDueDate("NET_60", null, null, anchor);
        assertThat(r4.terms()).isEqualTo(PaymentTermsUtils.PaymentTerms.NET_60);
        assertThat(r4.dueDate()).isEqualTo(LocalDate.of(2026, 12, 31));

        var r5 = PaymentTermsUtils.resolveTermsAndDueDate("CUSTOM", LocalDate.of(2026, 12, 15), null, anchor);
        assertThat(r5.terms()).isEqualTo(PaymentTermsUtils.PaymentTerms.CUSTOM);
        assertThat(r5.dueDate()).isEqualTo(LocalDate.of(2026, 12, 15));

        assertThatThrownBy(() -> PaymentTermsUtils.resolveTermsAndDueDate("CUSTOM", null, null, anchor))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> PaymentTermsUtils.normalizeCompanyDefaultTerms("CUSTOM"))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void computesPaymentStatusForEmptyDraftZeroChargeAndSettledOrders() {
        assertThat(PaymentTermsUtils.computePaymentStatus("PENDING", false, BigDecimal.ZERO, BigDecimal.ZERO))
                .isEqualTo("UNPAID");
        assertThat(PaymentTermsUtils.computePaymentStatus("PENDING", true, BigDecimal.ZERO, BigDecimal.ZERO))
                .isEqualTo("PAID");
        assertThat(PaymentTermsUtils.computePaymentStatus("IN_PROGRESS", true, new BigDecimal("100.0000"), BigDecimal.ZERO))
                .isEqualTo("UNPAID");
        assertThat(PaymentTermsUtils.computePaymentStatus("IN_PROGRESS", true, new BigDecimal("100.0000"), new BigDecimal("40.0000")))
                .isEqualTo("PARTIALLY_PAID");
        assertThat(PaymentTermsUtils.computePaymentStatus("SHIPPED", true, new BigDecimal("100.0000"), new BigDecimal("100.0000")))
                .isEqualTo("PAID");
        assertThat(PaymentTermsUtils.computePaymentStatus("CANCELLED", true, new BigDecimal("100.0000"), BigDecimal.ZERO))
                .isEqualTo("UNPAID");
    }

    @Test
    void classifiesAgingBucketsOnExactBoundaries() {
        LocalDate due = LocalDate.of(2026, 10, 1);

        assertThat(PaymentTermsUtils.daysOverdue("IN_PROGRESS", new BigDecimal("50"), due, due)).isZero();
        assertThat(PaymentTermsUtils.classifyAgingBucket(0)).isEqualTo(PaymentTermsUtils.AgingBucket.CURRENT);

        assertThat(PaymentTermsUtils.daysOverdue("IN_PROGRESS", new BigDecimal("50"), due, due.plusDays(1))).isEqualTo(1);
        assertThat(PaymentTermsUtils.classifyAgingBucket(1)).isEqualTo(PaymentTermsUtils.AgingBucket.DAYS_1_30);
        assertThat(PaymentTermsUtils.classifyAgingBucket(30)).isEqualTo(PaymentTermsUtils.AgingBucket.DAYS_1_30);

        assertThat(PaymentTermsUtils.classifyAgingBucket(31)).isEqualTo(PaymentTermsUtils.AgingBucket.DAYS_31_60);
        assertThat(PaymentTermsUtils.classifyAgingBucket(60)).isEqualTo(PaymentTermsUtils.AgingBucket.DAYS_31_60);

        assertThat(PaymentTermsUtils.classifyAgingBucket(61)).isEqualTo(PaymentTermsUtils.AgingBucket.DAYS_61_PLUS);
        assertThat(PaymentTermsUtils.daysOverdue("SHIPPED", BigDecimal.ZERO, due, due.plusDays(90))).isZero();
    }
}

