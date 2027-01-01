package com.ims.shared;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AmountInWordsTest {

    @ParameterizedTest
    @CsvSource({
            "359901.47, Three Hundred Fifty Nine Thousand Nine Hundred One and Cents Forty Seven Only",
            "0, Zero Only",
            "0.05, Zero and Cents Five Only",
            "1000000, One Million Only",
            "1000013.999, One Million Fourteen Only",
            "20110, Twenty Thousand One Hundred Ten Only",
            "1000000000000000000, One Quintillion Only",
            "9223372036854775808.50, Nine Quintillion Two Hundred Twenty Three Quadrillion Three Hundred Seventy Two Trillion "
                    + "Thirty Six Billion Eight Hundred Fifty Four Million Seven Hundred Seventy Five Thousand "
                    + "Eight Hundred Eight and Cents Fifty Only"
    })
    void writesTheAmountInWords(BigDecimal amount, String words) {
        assertThat(AmountInWords.of(amount)).isEqualTo(words);
    }

    @Test
    void rejectsAnAmountThatHasNoWords() {
        assertThat(AmountInWords.of(BigDecimal.TEN.pow(30).subtract(BigDecimal.ONE))).startsWith("Nine Hundred Ninety Nine Octillion");
        assertThatThrownBy(() -> AmountInWords.of(BigDecimal.TEN.pow(30)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("too large");
    }
}
