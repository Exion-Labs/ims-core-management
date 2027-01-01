package com.ims.shared;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class AmountInWordsTest {

    @ParameterizedTest
    @CsvSource({
            "359901.47, Three Hundred Fifty Nine Thousand Nine Hundred One and Cents Forty Seven Only",
            "0, Zero Only",
            "0.05, Zero and Cents Five Only",
            "1000000, One Million Only",
            "1000013.999, One Million Fourteen Only",
            "20110, Twenty Thousand One Hundred Ten Only"
    })
    void writesTheAmountInWords(BigDecimal amount, String words) {
        assertThat(AmountInWords.of(amount)).isEqualTo(words);
    }
}
