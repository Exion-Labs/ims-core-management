package com.ims.partner.application;

import com.ims.partner.domain.model.ExchangeRate;
import com.ims.partner.infrastructure.persistence.ExchangeRateRepository;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.ExchangeRateUpdatedEvent;
import com.ims.shared.exception.*;

import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.PartnerAuditEntry;
import com.ims.common.audit.snapshot.PartnerSnapshots.ExchangeRateSnapshot;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.identity.spi.TenantReadPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class CurrencyService implements CurrencyConversionPort {

    private static final Map<String, BigDecimal> DEFAULT_USD_RATES = Map.of(
            "USD", BigDecimal.ONE,
            "EUR", new BigDecimal("0.920000"),
            "GBP", new BigDecimal("0.790000"),
            "JPY", new BigDecimal("152.500000"),
            "CAD", new BigDecimal("1.380000"),
            "CHF", new BigDecimal("0.880000"),
            "AUD", new BigDecimal("1.520000"),
            "SGD", new BigDecimal("1.340000")
    );

    private final ExchangeRateRepository exchangeRateRepository;
    private final TenantReadPort tenantReadPort;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditRecorder auditRecorder;

    public CurrencyService(
            ExchangeRateRepository exchangeRateRepository,
            TenantReadPort tenantReadPort,
            ApplicationEventPublisher eventPublisher,
            AuditRecorder auditRecorder
    ) {
        this.exchangeRateRepository = exchangeRateRepository;
        this.tenantReadPort = tenantReadPort;
        this.eventPublisher = eventPublisher;
        this.auditRecorder = auditRecorder;
    }

    @Transactional
    public void ensureDefaultRatesSeeded() {
        for (Map.Entry<String, BigDecimal> entry : DEFAULT_USD_RATES.entrySet()) {
            if (exchangeRateRepository.findByBaseCurrencyAndTargetCurrency("USD", entry.getKey()).isEmpty()) {
                ExchangeRate er = new ExchangeRate();
                er.setBaseCurrency("USD");
                er.setTargetCurrency(entry.getKey());
                er.setRate(entry.getValue());
                er.setUpdatedAt(Instant.now());
                exchangeRateRepository.save(er);
            }
        }
    }

    @Transactional(readOnly = true)
    public List<ExchangeRate> listExchangeRates() {
        return exchangeRateRepository.findAllByOrderByTargetCurrencyAsc();
    }

    @Transactional
    @RequiresFeature(Feature.MULTI_CURRENCY)
    public ExchangeRate upsertExchangeRate(String targetCurrency, BigDecimal rate) {
        if (targetCurrency == null || targetCurrency.trim().length() != 3) {
            throw new ValidationException("Currency code must be a 3-letter ISO code");
        }
        if (rate == null || rate.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("Exchange rate must be positive");
        }
        String upperTarget = targetCurrency.trim().toUpperCase(Locale.ROOT);
        ExchangeRate existing = exchangeRateRepository.findByBaseCurrencyAndTargetCurrency("USD", upperTarget).orElse(null);
        ExchangeRateSnapshot before = existing != null
                ? new ExchangeRateSnapshot(existing.getId(), existing.getBaseCurrency(), existing.getTargetCurrency(), existing.getRate())
                : null;
        ExchangeRate er = existing != null ? existing : new ExchangeRate();
        if (existing == null) {
            er.setBaseCurrency("USD");
            er.setTargetCurrency(upperTarget);
        }
        er.setRate(rate);
        er.setUpdatedAt(Instant.now());
        ExchangeRate saved = exchangeRateRepository.saveAndFlush(er);
        if (TenantContext.isBound()) {
            auditRecorder.record(PartnerAuditEntry.upsertExchangeRate(
                    before,
                    new ExchangeRateSnapshot(saved.getId(), saved.getBaseCurrency(), saved.getTargetCurrency(), saved.getRate())
            ));
        }
        eventPublisher.publishEvent(new ExchangeRateUpdatedEvent(upperTarget, rate));
        return saved;
    }

    @Transactional(readOnly = true)
    public String getTenantBaseCurrency() {
        return tenantReadPort.getCurrentTenantBaseCurrency();
    }

    /**
     * Converts an amount from fromCurrency to toCurrency at read/rollup time using USD as pivot currency.
     */
    @Transactional(readOnly = true)
    public BigDecimal convert(BigDecimal amount, String fromCurrency, String toCurrency) {
        if (amount == null) {
            return BigDecimal.ZERO;
        }
        String from = (fromCurrency == null || fromCurrency.isBlank()) ? "USD" : fromCurrency.trim().toUpperCase(Locale.ROOT);
        String to = (toCurrency == null || toCurrency.isBlank()) ? "USD" : toCurrency.trim().toUpperCase(Locale.ROOT);
        if (from.equals(to)) {
            return amount;
        }
        BigDecimal fromRate = rateFromUsd(from);
        BigDecimal toRate = rateFromUsd(to);
        BigDecimal inUsd = amount.divide(fromRate, 8, RoundingMode.HALF_UP);
        return inUsd.multiply(toRate).setScale(4, RoundingMode.HALF_UP);
    }

    private BigDecimal rateFromUsd(String currency) {
        if ("USD".equals(currency)) {
            return BigDecimal.ONE;
        }
        return exchangeRateRepository.findByBaseCurrencyAndTargetCurrency("USD", currency)
                .map(ExchangeRate::getRate)
                .orElseGet(() -> DEFAULT_USD_RATES.getOrDefault(currency, BigDecimal.ONE));
    }
}
