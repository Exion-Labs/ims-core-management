package com.ims.shared;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Writes an amount in words for bills. The portal has the same rules in lib/amount-in-words.ts. */
public final class AmountInWords {

    private static final String[] SMALL = {
            "Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten", "Eleven", "Twelve",
            "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen", "Eighteen", "Nineteen"
    };
    private static final String[] TENS = {
            "", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety"
    };
    private static final String[] SCALES = {"", " Thousand", " Million", " Billion", " Trillion", " Quadrillion"};

    private AmountInWords() {
    }

    public static String of(BigDecimal amount) {
        BigDecimal value = (amount == null ? BigDecimal.ZERO : amount).abs().setScale(2, RoundingMode.HALF_UP);
        long whole = value.longValue();
        int cents = value.remainder(BigDecimal.ONE).movePointRight(2).intValue();
        return whole(whole) + (cents > 0 ? " and Cents " + belowThousand(cents) : "") + " Only";
    }

    private static String whole(long value) {
        if (value == 0) {
            return SMALL[0];
        }
        String words = "";
        for (int scale = 0; value > 0; scale++, value /= 1000) {
            int group = (int) (value % 1000);
            if (group > 0) {
                words = belowThousand(group) + SCALES[scale] + (words.isEmpty() ? "" : " " + words);
            }
        }
        return words;
    }

    private static String belowThousand(int value) {
        if (value >= 100) {
            return SMALL[value / 100] + " Hundred" + (value % 100 > 0 ? " " + belowThousand(value % 100) : "");
        }
        if (value >= 20) {
            return TENS[value / 10] + (value % 10 > 0 ? " " + SMALL[value % 10] : "");
        }
        return SMALL[value];
    }
}
