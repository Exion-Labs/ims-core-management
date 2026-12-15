package com.ims.partner.spi;

import com.ims.shared.exception.BusinessRuleException;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * Public port for tenant base currency lookup, single-currency enforcement, and FX conversion.
 */
public interface CurrencyConversionPort {

    String getTenantBaseCurrency();

    BigDecimal convert(BigDecimal amount, String fromCurrency, String toCurrency);

    default String requireTenantBaseCurrency(String requestedCurrency) {
        String base = getTenantBaseCurrency();
        if (requestedCurrency == null || requestedCurrency.isBlank()) {
            return base;
        }
        String normalized = requestedCurrency.trim().toUpperCase(Locale.ROOT);
        if (!normalized.equalsIgnoreCase(base)) {
            throw new BusinessRuleException(
                    "Currency '" + normalized + "' is not allowed; all records must use the tenant base currency (" + base + ")"
            );
        }
        return base;
    }
}
