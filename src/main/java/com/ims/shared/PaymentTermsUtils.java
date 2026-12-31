package com.ims.shared;

import com.ims.shared.exception.ValidationException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Set;

/**
 * Pure, zero-dependency utility for B2B payment terms, due dates,
 * persisted order payment status derivation, and AR aging buckets.
 */
public final class PaymentTermsUtils {

    private PaymentTermsUtils() {
    }

    public enum PaymentTerms {
        DUE_ON_RECEIPT(0),
        NET_15(15),
        NET_30(30),
        NET_60(60),
        CUSTOM(-1);

        private final int days;

        PaymentTerms(int days) {
            this.days = days;
        }

        public int days() {
            return days;
        }

        /** The order is due a number of days after delivery. */
        public boolean hasCreditDays() {
            return days > 0;
        }
    }

    public enum AgingBucket {
        CURRENT,
        DAYS_1_30,
        DAYS_31_60,
        DAYS_61_PLUS
    }

    /** {@code dueFromDelivery} means that each delivery sets the due date again; until the first one it is null. */
    public record ResolvedTerms(PaymentTerms terms, LocalDate dueDate, boolean dueFromDelivery) {}

    public static PaymentTerms normalizeCompanyDefaultTerms(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        PaymentTerms parsed;
        try {
            parsed = PaymentTerms.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid defaultPaymentTerms: " + raw
                    + " (expected DUE_ON_RECEIPT, NET_15, NET_30, or NET_60)");
        }
        if (parsed == PaymentTerms.CUSTOM) {
            throw new ValidationException("Company defaultPaymentTerms cannot be CUSTOM");
        }
        return parsed;
    }

    public static PaymentTerms parseTermsOrDefault(String raw, PaymentTerms fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback != null ? fallback : PaymentTerms.DUE_ON_RECEIPT;
        }
        try {
            return PaymentTerms.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid paymentTerms: " + raw);
        }
    }

    /** Credit days count from the latest delivery. A due date that is given explicitly stays fixed. */
    public static ResolvedTerms resolveTermsAndDueDate(
            String requestedTerms,
            LocalDate requestedDueDate,
            String partnerDefaultTerms,
            LocalDate orderDate,
            LocalDate lastDeliveryDate
    ) {

        if ((requestedTerms == null || requestedTerms.isBlank()) && requestedDueDate != null) {
            return new ResolvedTerms(PaymentTerms.CUSTOM, requestedDueDate, false);
        }

        PaymentTerms fallback = normalizeCompanyDefaultTerms(partnerDefaultTerms);
        PaymentTerms terms = parseTermsOrDefault(requestedTerms, fallback);

        if (terms == PaymentTerms.CUSTOM) {
            if (requestedDueDate == null) {
                throw new ValidationException("dueDate is required when paymentTerms is CUSTOM");
            }
            return new ResolvedTerms(PaymentTerms.CUSTOM, requestedDueDate, false);
        }
        if (requestedDueDate != null) {
            return new ResolvedTerms(terms, requestedDueDate, false);
        }
        return terms.hasCreditDays()
                ? new ResolvedTerms(terms, dueAfterDelivery(terms.name(), lastDeliveryDate), true)
                : new ResolvedTerms(terms, orderDate, false);
    }

    public static LocalDate dueAfterDelivery(String terms, LocalDate lastDeliveryDate) {
        return lastDeliveryDate != null
                ? lastDeliveryDate.plusDays(PaymentTerms.valueOf(terms).days())
                : null;
    }

    /** The due date for a printed document, or the credit period while nothing has been delivered. */
    public static String describeDueDate(String terms, LocalDate dueDate) {
        if (dueDate != null) {
            return dueDate.toString();
        }
        PaymentTerms parsed = parseTermsOrDefault(terms, null);
        return parsed.hasCreditDays() ? parsed.days() + " days after delivery" : "—";
    }

    public static String computePaymentStatus(
            String orderStatus,
            boolean hasLinesOrExtras,
            BigDecimal totalAmount,
            BigDecimal netSettledAmount
    ) {
        if ("CANCELLED".equalsIgnoreCase(orderStatus)) {
            return "UNPAID";
        }
        BigDecimal total = totalAmount != null
                ? totalAmount.setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal settled = netSettledAmount != null
                ? netSettledAmount.setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        if (total.compareTo(BigDecimal.ZERO) <= 0 && settled.compareTo(BigDecimal.ZERO) <= 0) {
            return hasLinesOrExtras ? "PAID" : "UNPAID";
        }
        if (settled.compareTo(BigDecimal.ZERO) <= 0) {
            return "UNPAID";
        }
        if (settled.compareTo(total) >= 0) {
            return "PAID";
        }
        return "PARTIALLY_PAID";
    }

    public static long daysOverdue(
            String orderStatus,
            BigDecimal balanceDue,
            LocalDate dueDate,
            LocalDate asOfDate
    ) {
        if ("CANCELLED".equalsIgnoreCase(orderStatus)) {
            return 0L;
        }
        if (balanceDue == null || balanceDue.compareTo(BigDecimal.ZERO) <= 0) {
            return 0L;
        }
        if (dueDate == null) {
            return 0L;
        }
        LocalDate ref = asOfDate != null ? asOfDate : LocalDate.now();
        if (!ref.isAfter(dueDate)) {
            return 0L;
        }
        return ChronoUnit.DAYS.between(dueDate, ref);
    }

    public static AgingBucket classifyAgingBucket(long daysOverdue) {
        if (daysOverdue <= 0) {
            return AgingBucket.CURRENT;
        }
        if (daysOverdue <= 30) {
            return AgingBucket.DAYS_1_30;
        }
        if (daysOverdue <= 60) {
            return AgingBucket.DAYS_31_60;
        }
        return AgingBucket.DAYS_61_PLUS;
    }

    public static <E extends Enum<E>> String normalizeEnumValue(
            String raw,
            Class<E> enumClass,
            E defaultValue,
            String fieldName
    ) {
        if (raw == null || raw.isBlank()) {
            return defaultValue.name();
        }
        try {
            return Enum.valueOf(enumClass, raw.trim().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid " + fieldName + ": " + raw);
        }
    }

    public static String normalizePaymentMethod(String raw, String defaultMethod, Set<String> allowedMethods) {
        if (raw == null || raw.isBlank()) {
            return defaultMethod;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowedMethods.contains(norm)) {
            throw new ValidationException("Invalid paymentMethod: " + raw);
        }
        return norm;
    }
}

