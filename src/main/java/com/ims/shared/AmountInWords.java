package com.ims.shared;

import java.math.BigDecimal;
import java.math.BigInteger;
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
    private static final String[] SCALES = {"", " Thousand", " Million", " Billion", " Trillion", " Quadrillion", " Quintillion",
            " Sextillion", " Septillion", " Octillion"};
    private static final BigInteger THOUSAND = BigInteger.valueOf(1000);
    private static final BigInteger LIMIT = THOUSAND.pow(SCALES.length);

    private AmountInWords() {
    }

    public static String of(BigDecimal amount) {
        BigDecimal value = (amount == null ? BigDecimal.ZERO : amount).abs().setScale(2, RoundingMode.HALF_UP);
        BigInteger whole = value.toBigInteger();
        if (whole.compareTo(LIMIT) >= 0) {
            throw new IllegalArgumentException("Amount is too large to write in words: " + value.toPlainString());
        }
        int cents = value.remainder(BigDecimal.ONE).movePointRight(2).intValue();
        return whole(whole) + (cents > 0 ? " and Cents " + belowThousand(cents) : "") + " Only";
    }

    private static String whole(BigInteger value) {
        if (value.signum() == 0) {
            return SMALL[0];
        }
        String words = "";
        for (int scale = 0; value.signum() > 0; scale++, value = value.divide(THOUSAND)) {
            int group = value.mod(THOUSAND).intValue();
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
