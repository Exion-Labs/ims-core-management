package com.ims.shared;

import com.ims.shared.exception.ValidationException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure, deterministic calculator for line-item percentage discounts and order-level
 * percentage or fixed discounts with remainder-safe pro-ration across lines.
 */
public final class OrderDiscountCalculator {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final int TOTAL_SCALE = Money.SCALE;
    private static final int PERCENT_SCALE = 4;
    private static final int PRICE_SCALE = Money.UNIT_PRICE_SCALE;
    private static final int SHARE_SCALE = 10;

    private OrderDiscountCalculator() {
    }

    public enum DiscountType {
        NONE,
        PERCENT,
        FIXED
    }

    public record NormalizedHeaderDiscount(DiscountType type, BigDecimal value) {}

    public record LineInput<T>(
            T key,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal discountPercent,
            BigDecimal fixedDiscountPerUnit,
            BigDecimal fixedDiscountUnits
    ) {
        public LineInput(T key, BigDecimal quantity, BigDecimal unitPrice, BigDecimal discountPercent) {
            this(key, quantity, unitPrice, discountPercent, null, null);
        }
    }

    /** A line's share of a fixed order discount, saved once goods on the order have moved. */
    public record DiscountShare(BigDecimal perUnit, BigDecimal units) {}

    public record LineBreakdown<T>(
            T key,
            BigDecimal discountPercent,
            BigDecimal grossLineTotal,
            BigDecimal lineDiscountAmount,
            BigDecimal netUnitPrice,
            BigDecimal lineTotal,
            BigDecimal allocatedOrderDiscount,
            BigDecimal effectiveLineTotal,
            BigDecimal effectiveUnitPrice
    ) {}

    public record OrderBreakdown<T>(
            BigDecimal grossSubtotal,
            BigDecimal lineDiscountTotal,
            BigDecimal subtotal,
            DiscountType discountType,
            BigDecimal discountValue,
            BigDecimal orderDiscountAmount,
            BigDecimal netMerchandiseTotal,
            BigDecimal totalDiscountAmount,
            List<LineBreakdown<T>> lines,
            Map<T, LineBreakdown<T>> linesByKey
    ) {}

    public static BigDecimal normalizeDiscountPercent(BigDecimal rawPercent) {
        if (rawPercent == null) {
            return BigDecimal.ZERO.setScale(PERCENT_SCALE, RoundingMode.HALF_UP);
        }
        if (rawPercent.compareTo(BigDecimal.ZERO) < 0 || rawPercent.compareTo(HUNDRED) > 0) {
            throw new ValidationException("discountPercent must be between 0 and 100");
        }
        return rawPercent.setScale(PERCENT_SCALE, RoundingMode.HALF_UP);
    }

    public static NormalizedHeaderDiscount normalizeHeaderDiscount(String rawType, BigDecimal rawValue) {
        if (rawType == null || rawType.isBlank()) {
            if (rawValue != null && rawValue.compareTo(BigDecimal.ZERO) > 0) {
                throw new ValidationException("discountType is required when discountValue is greater than 0");
            }
            return new NormalizedHeaderDiscount(DiscountType.NONE, BigDecimal.ZERO.setScale(PRICE_SCALE, RoundingMode.HALF_UP));
        }

        DiscountType type;
        try {
            type = DiscountType.valueOf(rawType.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid discountType: " + rawType + " (expected NONE, PERCENT, or FIXED)");
        }

        BigDecimal val = rawValue != null ? rawValue : BigDecimal.ZERO;
        if (val.compareTo(BigDecimal.ZERO) < 0) {
            throw new ValidationException("discountValue must be >= 0");
        }

        return switch (type) {
            case NONE -> {
                if (val.compareTo(BigDecimal.ZERO) > 0) {
                    throw new ValidationException("discountValue must be 0 when discountType is NONE");
                }
                yield new NormalizedHeaderDiscount(DiscountType.NONE, BigDecimal.ZERO.setScale(PRICE_SCALE, RoundingMode.HALF_UP));
            }
            case PERCENT -> {
                if (val.compareTo(HUNDRED) > 0) {
                    throw new ValidationException("Percentage discountValue must be between 0 and 100");
                }
                yield new NormalizedHeaderDiscount(DiscountType.PERCENT, val.setScale(PRICE_SCALE, RoundingMode.HALF_UP));
            }
            case FIXED -> new NormalizedHeaderDiscount(DiscountType.FIXED, val.setScale(PRICE_SCALE, RoundingMode.HALF_UP));
        };
    }

    public static DiscountShare discountShare(LineBreakdown<?> line, BigDecimal quantity) {
        BigDecimal perUnit = quantity.signum() > 0
                ? line.allocatedOrderDiscount().divide(quantity, SHARE_SCALE, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        return new DiscountShare(perUnit, quantity);
    }

    public static void validateFixedDiscountWithinSubtotal(
            DiscountType discountType,
            BigDecimal discountValue,
            BigDecimal subtotal,
            boolean hasLines
    ) {
        if (discountType == DiscountType.FIXED && hasLines && discountValue != null) {
            BigDecimal safeSubtotal = subtotal != null ? subtotal : BigDecimal.ZERO;
            if (discountValue.compareTo(safeSubtotal) > 0) {
                throw new ValidationException(
                        "Fixed order discount (" + discountValue + ") cannot exceed merchandise subtotal (" + safeSubtotal + ")"
                );
            }
        }
    }

    public static <T> OrderBreakdown<T> compute(
            List<LineInput<T>> inputs,
            String rawDiscountType,
            BigDecimal rawDiscountValue
    ) {
        NormalizedHeaderDiscount header = normalizeHeaderDiscount(rawDiscountType, rawDiscountValue);
        List<LineInput<T>> safeInputs = inputs != null ? inputs : List.of();

        BigDecimal grossSubtotal = BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal lineDiscountTotal = BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal subtotal = BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);

        record PreliminaryLine<T>(
                T key,
                BigDecimal quantity,
                BigDecimal unitPrice,
                BigDecimal discountPercent,
                BigDecimal grossLineTotal,
                BigDecimal lineDiscountAmount,
                BigDecimal netUnitPrice,
                BigDecimal lineTotal
        ) {}

        List<PreliminaryLine<T>> prelim = new ArrayList<>(safeInputs.size());
        int lastPositiveIdx = -1;

        for (int i = 0; i < safeInputs.size(); i++) {
            LineInput<T> in = safeInputs.get(i);
            BigDecimal qty = in.quantity() != null ? in.quantity() : BigDecimal.ZERO;
            BigDecimal pct = in.discountPercent() != null ? in.discountPercent() : BigDecimal.ZERO;
            if (pct.compareTo(BigDecimal.ZERO) < 0) pct = BigDecimal.ZERO;
            if (pct.compareTo(HUNDRED) > 0) pct = HUNDRED;

            BigDecimal gross;
            BigDecimal lineDisc;
            BigDecimal netUnit;
            BigDecimal lineTotal;

            if (in.unitPrice() == null) {
                gross = BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
                lineDisc = BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
                netUnit = null;
                lineTotal = BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
            } else {
                gross = qty.multiply(in.unitPrice()).setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
                lineDisc = pct.compareTo(BigDecimal.ZERO) == 0
                        ? BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP)
                        : gross.multiply(pct).divide(HUNDRED, TOTAL_SCALE, RoundingMode.HALF_UP);
                lineTotal = gross.subtract(lineDisc).setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
                BigDecimal factor = HUNDRED.subtract(pct).divide(HUNDRED, 10, RoundingMode.HALF_UP);
                netUnit = in.unitPrice().multiply(factor).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
            }

            grossSubtotal = grossSubtotal.add(gross);
            lineDiscountTotal = lineDiscountTotal.add(lineDisc);
            subtotal = subtotal.add(lineTotal);
            if (lineTotal.compareTo(BigDecimal.ZERO) > 0) {
                lastPositiveIdx = i;
            }
            prelim.add(new PreliminaryLine<>(in.key(), qty, in.unitPrice(), pct, gross, lineDisc, netUnit, lineTotal));
        }

        // Once shares are saved, each line keeps its own and lines or units added later receive none.
        boolean sharesSaved = header.type() == DiscountType.FIXED
                && safeInputs.stream().anyMatch(in -> in.fixedDiscountPerUnit() != null);
        List<BigDecimal> savedShares = new ArrayList<>();
        if (sharesSaved) {
            BigDecimal totalShare = BigDecimal.ZERO.setScale(PRICE_SCALE, RoundingMode.HALF_UP);
            for (int i = 0; i < safeInputs.size(); i++) {
                LineInput<T> in = safeInputs.get(i);
                BigDecimal share = BigDecimal.ZERO;
                if (in.fixedDiscountPerUnit() != null) {
                    share = in.fixedDiscountPerUnit()
                            .multiply(prelim.get(i).quantity().min(in.fixedDiscountUnits()))
                            .min(prelim.get(i).lineTotal());
                }
                share = share.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
                savedShares.add(share);
                totalShare = totalShare.add(share);
            }
            header = new NormalizedHeaderDiscount(DiscountType.FIXED, totalShare);
        }

        BigDecimal orderDiscountAmount = switch (header.type()) {
            case NONE -> BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
            case PERCENT -> subtotal.multiply(header.value()).divide(HUNDRED, TOTAL_SCALE, RoundingMode.HALF_UP);
            case FIXED -> header.value().setScale(TOTAL_SCALE, RoundingMode.HALF_UP).min(subtotal);
        };

        BigDecimal netMerchandiseTotal = subtotal.subtract(orderDiscountAmount).setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal totalDiscountAmount = lineDiscountTotal.add(orderDiscountAmount).setScale(TOTAL_SCALE, RoundingMode.HALF_UP);

        List<LineBreakdown<T>> resultLines = new ArrayList<>(prelim.size());
        Map<T, LineBreakdown<T>> byKey = new LinkedHashMap<>();

        BigDecimal allocatedSoFar = BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
        for (int i = 0; i < prelim.size(); i++) {
            PreliminaryLine<T> p = prelim.get(i);
            BigDecimal allocated;
            if (sharesSaved) {
                allocated = savedShares.get(i);
            } else if (orderDiscountAmount.compareTo(BigDecimal.ZERO) == 0
                    || subtotal.compareTo(BigDecimal.ZERO) <= 0
                    || p.lineTotal().compareTo(BigDecimal.ZERO) <= 0) {
                allocated = BigDecimal.ZERO.setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
            } else if (i == lastPositiveIdx) {
                allocated = orderDiscountAmount.subtract(allocatedSoFar).setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
            } else {
                allocated = p.lineTotal()
                        .multiply(orderDiscountAmount)
                        .divide(subtotal, TOTAL_SCALE, RoundingMode.HALF_UP);
                allocatedSoFar = allocatedSoFar.add(allocated);
            }

            BigDecimal effectiveTotal = p.lineTotal().subtract(allocated).setScale(TOTAL_SCALE, RoundingMode.HALF_UP);
            BigDecimal effectiveUnit;
            if (p.unitPrice() == null) {
                effectiveUnit = null;
            } else if (p.quantity().compareTo(BigDecimal.ZERO) > 0) {
                effectiveUnit = effectiveTotal.divide(p.quantity(), PRICE_SCALE, RoundingMode.HALF_UP);
            } else {
                effectiveUnit = BigDecimal.ZERO.setScale(PRICE_SCALE, RoundingMode.HALF_UP);
            }

            LineBreakdown<T> lb = new LineBreakdown<>(
                    p.key(),
                    p.discountPercent(),
                    p.grossLineTotal(),
                    p.lineDiscountAmount(),
                    p.netUnitPrice(),
                    p.lineTotal(),
                    allocated,
                    effectiveTotal,
                    effectiveUnit
            );
            resultLines.add(lb);
            if (p.key() != null) {
                byKey.put(p.key(), lb);
            }
        }

        return new OrderBreakdown<>(
                grossSubtotal,
                lineDiscountTotal,
                subtotal,
                header.type(),
                header.value(),
                orderDiscountAmount,
                netMerchandiseTotal,
                totalDiscountAmount,
                resultLines,
                byKey
        );
    }
}
