package com.ims.partner.spi;

import java.math.BigDecimal;

public record ExchangeRateUpdatedEvent(String targetCurrency, BigDecimal rate) {
}

