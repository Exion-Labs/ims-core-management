package com.ims.catalog.domain.service;

import com.ims.catalog.domain.model.ParameterTemplate;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PartParameterValidatorTest {

    private final PartParameterValidator validator = new PartParameterValidator();

    @Test
    void validatesUnitsAndNormalizesSiValues() {
        validator.validateTemplateUnits(null);
        validator.validateTemplateUnits("uF");
        assertThatThrownBy(() -> validator.validateTemplateUnits("bogusUnit"))
                .isInstanceOf(ValidationException.class);

        ParameterTemplate cap = new ParameterTemplate();
        cap.setUnits("F");
        var res = validator.validateAndNormalize(cap, "10 uF");
        assertThat(res.normalizedText()).isEqualTo("10 uF");
        assertThat(res.numericValue()).isCloseTo(1e-5, org.assertj.core.data.Offset.offset(1e-9));

        ParameterTemplate checkbox = new ParameterTemplate();
        checkbox.setCheckbox(true);
        assertThat(validator.validateAndNormalize(checkbox, "YES").normalizedText()).isEqualTo("true");
        assertThat(validator.validateAndNormalize(checkbox, "no").numericValue()).isEqualTo(0.0);

        assertThat(validator.parseRangeBound(cap, "1 mF")).isCloseTo(1e-3, org.assertj.core.data.Offset.offset(1e-9));
        assertThatThrownBy(() -> validator.parseRangeBound(cap, "5 V"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> validator.validateAndNormalize(cap, " "))
                .isInstanceOf(ValidationException.class);
    }
}
